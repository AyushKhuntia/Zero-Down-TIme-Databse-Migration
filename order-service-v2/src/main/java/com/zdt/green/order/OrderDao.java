package com.zdt.green.order;

import com.zdt.green.migration.MigrationFlags;
import com.zdt.green.migration.ReadSource;
import com.zdt.green.migration.SchemaInspector;
import com.zdt.green.migration.SchemaSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The order write and read path, built from JdbcTemplate rather than JPA.
 *
 * <p>That is a deliberate trade. A JPA entity fixes the column list at compile
 * time, so it can only ever be right about one schema state - and dropping a
 * mapped column takes the application down with it. Here the column list is
 * assembled per statement from the live schema plus the dual-write flag, which
 * is what lets one running process be correct before expand, during backfill,
 * and after contract.
 */
@Repository
public class OrderDao {

    private static final Logger log = LoggerFactory.getLogger(OrderDao.class);

    private static final RowMapper<OrderRecord> ROW_MAPPER = (rs, rowNum) -> {
        long customerId = rs.getLong("customer_id");
        Long boxedCustomerId = rs.wasNull() ? null : customerId;
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new OrderRecord(
                rs.getLong("id"),
                rs.getString("legacy_name"),
                boxedCustomerId,
                rs.getString("resolved_name"),
                rs.getBigDecimal("amount"),
                rs.getString("status"),
                createdAt == null ? null : createdAt.toLocalDateTime());
    };

    private final JdbcTemplate jdbc;
    private final SchemaInspector schema;
    private final MigrationFlags flags;

    public OrderDao(JdbcTemplate jdbc, SchemaInspector schema, MigrationFlags flags) {
        this.jdbc = jdbc;
        this.schema = schema;
        this.flags = flags;
    }

    /**
     * The dual write. Both columns are populated in a single INSERT, in one
     * transaction, so there is no window in which an order exists under one
     * representation but not the other. A second write to a second place would
     * need reconciliation; this needs none.
     */
    public long insert(String customerName, Long customerId, BigDecimal amount, String status,
                       LocalDateTime createdAt) {
        SchemaSnapshot current = schema.snapshot();

        List<String> columns = new ArrayList<>();
        List<Object> values = new ArrayList<>();

        if (current.customerNameColumn() && flags.isDualWriteEnabled()) {
            columns.add("customer_name");
            values.add(customerName);
        }
        if (current.customerIdColumn()) {
            columns.add("customer_id");
            values.add(customerId);
        }
        columns.add("amount");
        values.add(amount);
        columns.add("status");
        values.add(status);
        columns.add("created_at");
        values.add(Timestamp.valueOf(createdAt));

        String placeholders = String.join(", ", columns.stream().map(c -> "?").toList());
        String sql = "insert into orders (" + String.join(", ", columns) + ") values ("
                + placeholders + ") returning id";

        if (log.isDebugEnabled()) {
            log.debug("Insert column list for this schema state: {}", columns);
        }

        Long id = jdbc.queryForObject(sql, Long.class, values.toArray());
        return id == null ? -1L : id;
    }

    public List<OrderRecord> latest(int limit) {
        int size = Math.min(Math.max(limit, 1), 200);
        return jdbc.query(selectClause() + " order by o.id desc limit ?", ROW_MAPPER, size);
    }

    public Optional<OrderRecord> findById(long id) {
        List<OrderRecord> found = jdbc.query(selectClause() + " where o.id = ?", ROW_MAPPER, id);
        return found.isEmpty() ? Optional.empty() : Optional.of(found.get(0));
    }

    /**
     * Builds a SELECT whose result set always has the same column labels, whatever
     * the table currently looks like. Missing columns come back as typed NULLs, so
     * the row mapper never has to ask what phase we are in.
     *
     * <p>The legacy column is projected only while GREEN still needs it - while
     * reads still come from it, or dual-write still populates it. The moment
     * dual-write is switched off (the last step before the V4 drop) this stops
     * emitting {@code o.customer_name} altogether, so the column can be dropped
     * with no window in which a SELECT names a column that no longer exists. The
     * gate is the in-memory flag, which flips instantly, not the schema snapshot,
     * which is only polled every few seconds: waiting for the poll would leave a
     * few seconds of failed reads after each drop. By the time dual-write is off,
     * every order carries a customer_id (verification proved it), so the served
     * name comes from customers.name and dropping the legacy projection changes no
     * result.
     */
    private String selectClause() {
        SchemaSnapshot current = schema.snapshot();
        boolean stillNeedsLegacy = current.customerNameColumn()
                && (flags.getReadSource() == ReadSource.LEGACY || flags.isDualWriteEnabled());
        StringBuilder sql = new StringBuilder("select o.id, o.amount, o.status, o.created_at");

        sql.append(stillNeedsLegacy
                ? ", o.customer_name as legacy_name"
                : ", null::varchar as legacy_name");

        if (current.customerIdColumn()) {
            sql.append(", o.customer_id as customer_id, c.name as resolved_name");
        } else {
            sql.append(", null::bigint as customer_id, null::varchar as resolved_name");
        }

        sql.append(" from orders o");
        if (current.customerIdColumn()) {
            sql.append(" left join customers c on c.id = o.customer_id");
        }
        return sql.toString();
    }

    public long countOrders() {
        return firstLong("select count(*) from orders");
    }

    public long countCustomers() {
        return firstLong("select count(*) from customers");
    }

    public long countMigrated() {
        if (!schema.snapshot().customerIdColumn()) {
            return 0L;
        }
        return firstLong("select count(*) from orders where customer_id is not null");
    }

    public long countPendingBackfill() {
        if (!schema.snapshot().customerIdColumn()) {
            return 0L;
        }
        return firstLong("select count(*) from orders where customer_id is null");
    }

    /** Rows the backfill can never fix, because there is no name left to read. */
    public long countUnresolvable() {
        SchemaSnapshot current = schema.snapshot();
        if (!current.customerIdColumn() || !current.customerNameColumn()) {
            return 0L;
        }
        return firstLong("select count(*) from orders where customer_id is null and customer_name is null");
    }

    /** customer_id values pointing at a customer that does not exist. */
    public long countOrphanCustomerIds() {
        if (!schema.snapshot().customerIdColumn()) {
            return 0L;
        }
        return firstLong("""
                select count(*)
                from orders o
                left join customers c on c.id = o.customer_id
                where o.customer_id is not null and c.id is null
                """);
    }

    /** Rows where the two representations disagree - the check that catches a bad backfill. */
    public long countDisagreements() {
        SchemaSnapshot current = schema.snapshot();
        if (!current.customerIdColumn() || !current.customerNameColumn()) {
            return 0L;
        }
        return firstLong("""
                select count(*)
                from orders o
                join customers c on c.id = o.customer_id
                where o.customer_name is not null
                  and lower(btrim(o.customer_name)) <> lower(btrim(c.name))
                """);
    }

    private long firstLong(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }
}
