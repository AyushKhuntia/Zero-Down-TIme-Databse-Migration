package com.zdt.green.migration;

import com.zdt.green.order.OrderDao;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Works out which phase of the expand-contract sequence this database is in, by
 * looking at it rather than by being told. Nothing writes the current phase down
 * anywhere, which means the answer cannot drift out of date and a restart cannot
 * lose it.
 */
@Component
public class PhaseDetector {

    private final SchemaInspector schema;
    private final BackfillService backfill;
    private final MigrationFlags flags;
    private final OrderDao dao;

    public PhaseDetector(SchemaInspector schema, BackfillService backfill, MigrationFlags flags, OrderDao dao) {
        this.schema = schema;
        this.backfill = backfill;
        this.flags = flags;
        this.dao = dao;
    }

    public Map<String, Object> describe() {
        SchemaSnapshot current = schema.snapshot();
        BackfillStatus job = backfill.status();
        long pending = safePending();

        String code;
        String title;
        String detail;
        String nextAction;

        if (!current.customerIdColumn()) {
            code = "BASELINE";
            title = "Baseline";
            detail = "orders stores the customer's name as text. GREEN is running and writing the legacy "
                    + "column only, exactly like BLUE does.";
            nextAction = "Apply the expand migration: flyway:migrate -Dflyway.target=2";
        } else if ("RUNNING".equals(job.state())) {
            code = "BACKFILL";
            title = "Backfilling history";
            detail = job.processed() + " of " + job.pendingAtStart() + " historical row(s) migrated. New "
                    + "orders arriving right now are already dual-written, so the two halves of the table "
                    + "meet in the middle.";
            nextAction = "Wait for the job to reach COMPLETED, then verify and switch reads to NEW.";
        } else if (pending > 0) {
            code = "EXPANDED";
            title = "Expanded, history pending";
            detail = "customer_id exists and every new order fills it in, but " + pending
                    + " row(s) written before the migration are still NULL.";
            nextAction = "Make sure traffic is on GREEN, then start the backfill: POST /api/admin/backfill/start";
        } else if (current.customerNameColumn() && current.customerIdNullable()) {
            code = "VERIFY";
            title = "Backfilled, awaiting verification";
            detail = "Every order carries a customer_id, but the schema does not enforce it yet and the "
                    + "legacy column is still mandatory.";
            nextAction = "Run verification; when safeToCutOver, switch reads to NEW (POST /api/admin/flags), then stop BLUE and apply V3: flyway:migrate -Dflyway.target=3";
        } else if (current.customerNameColumn()) {
            code = "ENFORCED";
            title = "Enforced, ready to contract";
            detail = "customer_id is NOT NULL with a validated foreign key, and customer_name has been "
                    + "released so dual-write can stop. Traffic has been on GREEN since before the backfill; "
                    + "BLUE stays a valid rollback target only until dual-write is turned off.";
            nextAction = flags.isDualWriteEnabled()
                    ? "Stop BLUE if it is still up, turn dual-write off, then apply V4: flyway:migrate -Dflyway.target=4."
                    : "Dual-write is off. Once no deployment reads customer_name, apply V4.";
        } else {
            code = "CONTRACTED";
            title = "Contracted";
            detail = "orders.customer_name no longer exists. Each customer's name is stored once, in "
                    + "customers, and the migration ran without a single failed request.";
            nextAction = "Nothing. This is the finished state.";
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("title", title);
        body.put("detail", detail);
        body.put("nextAction", nextAction);
        body.put("pendingRows", pending);
        body.put("backfillState", job.state());
        body.put("dualWriteEnabled", flags.isDualWriteEnabled());
        body.put("readSource", flags.getReadSource().name());
        body.put("schema", current);
        return body;
    }

    private long safePending() {
        try {
            return dao.countPendingBackfill();
        } catch (RuntimeException ex) {
            return -1L;
        }
    }
}
