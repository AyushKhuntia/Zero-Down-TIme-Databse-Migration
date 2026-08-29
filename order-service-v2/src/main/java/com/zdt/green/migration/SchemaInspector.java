package com.zdt.green.migration;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Asks PostgreSQL what the orders table looks like, every few seconds.
 *
 * <p>This is the component that removes the deployment from the critical path.
 * The alternative is a compile-time entity mapping, which means "the schema
 * changed" and "the code changed" have to happen at the same instant - and two
 * things that must happen at the same instant across a database and a fleet of
 * JVMs is the definition of downtime. Here, Flyway changes the database, this
 * class notices within five seconds, and the write path adjusts itself.
 */
@Component
public class SchemaInspector {

    private static final Logger log = LoggerFactory.getLogger(SchemaInspector.class);

    private static final String COLUMNS_SQL = """
            select column_name, is_nullable
            from information_schema.columns
            where table_schema = current_schema()
              and table_name = 'orders'
            order by ordinal_position
            """;

    private final JdbcTemplate jdbc;
    private volatile SchemaSnapshot snapshot = SchemaSnapshot.unknown("not inspected yet");

    public SchemaInspector(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void inspectOnStartup() {
        refresh();
        SchemaSnapshot current = snapshot;
        log.info("Startup schema inspection: customer_name={} customer_id={} version={}",
                current.customerNameColumn(), current.customerIdColumn(), current.schemaVersion());
    }

    @Scheduled(fixedDelayString = "${migration.schema-poll-ms:5000}")
    public void poll() {
        refresh();
    }

    public SchemaSnapshot snapshot() {
        return snapshot;
    }

    public synchronized SchemaSnapshot refresh() {
        try {
            Map<String, String> nullability = new LinkedHashMap<>();
            List<String> columns = new ArrayList<>();
            for (Map<String, Object> row : jdbc.queryForList(COLUMNS_SQL)) {
                String column = String.valueOf(row.get("column_name")).toLowerCase(Locale.ROOT);
                columns.add(column);
                nullability.put(column, String.valueOf(row.get("is_nullable")));
            }

            boolean hasName = columns.contains("customer_name");
            boolean hasId = columns.contains("customer_id");

            snapshot = new SchemaSnapshot(
                    hasName,
                    "YES".equalsIgnoreCase(nullability.get("customer_name")),
                    hasId,
                    "YES".equalsIgnoreCase(nullability.get("customer_id")),
                    constraintExists("fk_orders_customer"),
                    List.copyOf(columns),
                    schemaVersion(),
                    Instant.now().toString(),
                    null);
        } catch (Exception ex) {
            log.error("Schema inspection failed: {}", ex.getMessage());
            snapshot = SchemaSnapshot.unknown(ex.getMessage());
        }
        return snapshot;
    }

    private boolean constraintExists(String name) {
        try {
            Integer count = jdbc.queryForObject(
                    "select count(*) from pg_constraint where conname = ?", Integer.class, name);
            return count != null && count > 0;
        } catch (Exception ex) {
            return false;
        }
    }

    /** The highest applied Flyway version, so the dashboard can show V1/V2/V3/V4. */
    private String schemaVersion() {
        try {
            List<String> versions = jdbc.queryForList(
                    "select version from flyway_schema_history where success order by installed_rank desc limit 1",
                    String.class);
            return versions.isEmpty() ? "unknown" : "V" + versions.get(0);
        } catch (Exception ex) {
            return "unknown";
        }
    }
}
