package com.zdt.green.migration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One batch of the backfill, in one transaction.
 *
 * <p>This is a separate bean for a reason that bites everyone once: Spring's
 * {@code @Transactional} is implemented with a proxy, so a method calling another
 * method on {@code this} bypasses it entirely. A loop inside a
 * {@code @Transactional} class calling its own annotated method would run the
 * whole backfill in a single enormous transaction - millions of locked rows, one
 * failure losing all of the work, and a WAL the database cannot recycle. Crossing
 * a bean boundary per batch is what makes "commit every 1,000 rows" actually
 * commit every 1,000 rows.
 */
@Component
public class BackfillBatchProcessor {

    private static final Logger log = LoggerFactory.getLogger(BackfillBatchProcessor.class);

    /**
     * @param scanned rows the batch looked at
     * @param updated rows given a customer_id
     * @param skipped rows with no usable name, which no retry will ever fix
     * @param lastId  highest id seen, the cursor for the next batch
     */
    public record BatchResult(int scanned, int updated, int skipped, long lastId) {
    }

    private static final String SELECT_PENDING = """
            select id, customer_name
            from orders
            where customer_id is null
              and id > ?
            order by id
            limit ?
            """;

    /**
     * Idempotent by construction: the WHERE clause repeats "customer_id is null",
     * so if a dual-write filled this row in between the SELECT and the UPDATE, the
     * backfill declines to overwrite it. Re-running the whole job is a no-op.
     */
    private static final String UPDATE_ROW =
            "update orders set customer_id = ? where id = ? and customer_id is null";

    private final JdbcTemplate jdbc;
    private final CustomerResolver customerResolver;

    public BackfillBatchProcessor(JdbcTemplate jdbc, CustomerResolver customerResolver) {
        this.jdbc = jdbc;
        this.customerResolver = customerResolver;
    }

    @Transactional
    public BatchResult processBatch(long afterId, int batchSize) {
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT_PENDING, afterId, batchSize);
        if (rows.isEmpty()) {
            return new BatchResult(0, 0, 0, afterId);
        }

        List<Object[]> updates = new ArrayList<>(rows.size());
        long lastId = afterId;
        int skipped = 0;

        for (Map<String, Object> row : rows) {
            long id = ((Number) row.get("id")).longValue();
            lastId = Math.max(lastId, id);

            Object rawName = row.get("customer_name");
            Long customerId = customerResolver.resolve(rawName == null ? null : String.valueOf(rawName));
            if (customerId == null) {
                skipped++;
                continue;
            }
            updates.add(new Object[]{customerId, id});
        }

        if (!updates.isEmpty()) {
            jdbc.batchUpdate(UPDATE_ROW, updates);
        }
        if (skipped > 0) {
            log.warn("{} row(s) in this batch have no customer_name and cannot be backfilled", skipped);
        }

        return new BatchResult(rows.size(), updates.size(), skipped, lastId);
    }
}
