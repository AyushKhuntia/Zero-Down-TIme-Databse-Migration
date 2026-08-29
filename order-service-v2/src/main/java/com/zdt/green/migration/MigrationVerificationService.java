package com.zdt.green.migration;

import com.zdt.green.migration.VerificationReport.VerificationCheck;
import com.zdt.green.order.OrderDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Proves the migration worked, before anyone points GREEN's reads at the new column.
 *
 * <p>"The backfill logged no errors" is not proof. A backfill can finish cleanly
 * and still have skipped rows it could not resolve, written ids that point at
 * nothing, or quietly disagreed with the column it was copying. The five gating
 * checks below each correspond to a specific way this migration can be wrong, and
 * they are asked of the database rather than of the job's own counters - a job
 * that miscounted would also lie about having miscounted.
 *
 * <p>If any gating check fails, you do not flip GREEN's reads to the new column.
 * You fix the data and ask again.
 */
@Service
public class MigrationVerificationService {

    private static final Logger log = LoggerFactory.getLogger(MigrationVerificationService.class);

    private final OrderDao dao;
    private final SchemaInspector schema;

    public MigrationVerificationService(OrderDao dao, SchemaInspector schema) {
        this.dao = dao;
        this.schema = schema;
    }

    public VerificationReport verify() {
        SchemaSnapshot current = schema.refresh();

        long total = dao.countOrders();
        long migrated = dao.countMigrated();
        long pending = dao.countPendingBackfill();
        long customers = dao.countCustomers();
        long unresolvable = dao.countUnresolvable();
        long orphans = dao.countOrphanCustomerIds();
        long disagreements = dao.countDisagreements();

        List<VerificationCheck> gating = new ArrayList<>();
        List<VerificationCheck> progress = new ArrayList<>();

        // --- gating: these decide whether the cutover may happen ---------------
        gating.add(current.customerIdColumn()
                ? VerificationCheck.pass("Expand migration applied",
                        "orders.customer_id", "The new column exists and is writable.")
                : VerificationCheck.fail("Expand migration applied",
                        "missing", "orders.customer_id does not exist. Apply V2 before anything else."));

        if (!current.customerIdColumn()) {
            gating.add(VerificationCheck.skipped("Every order carries a customer_id",
                    "There is no customer_id column to check."));
        } else if (pending == 0) {
            gating.add(VerificationCheck.pass("Every order carries a customer_id",
                    count(migrated) + " / " + count(total),
                    "No row is left without a customer reference."));
        } else {
            gating.add(VerificationCheck.fail("Every order carries a customer_id",
                    count(pending) + " still NULL",
                    "The backfill has not covered these rows. Do not flip reads to the new column; run it again - "
                            + "it resumes rather than restarts."));
        }

        if (!current.customerIdColumn() || !current.customerNameColumn()) {
            gating.add(VerificationCheck.skipped("No order lost its customer",
                    "Both columns have to exist for this comparison to mean anything."));
        } else if (unresolvable == 0) {
            gating.add(VerificationCheck.pass("No order lost its customer", "0",
                    "Every pending row still has a name the backfill can read."));
        } else {
            gating.add(VerificationCheck.fail("No order lost its customer", count(unresolvable),
                    "These rows have neither a customer_id nor a customer_name. No retry can fix them; "
                            + "they need a decision from a human."));
        }

        if (!current.customerIdColumn()) {
            gating.add(VerificationCheck.skipped("Every customer_id resolves to a customer",
                    "There is no customer_id column to check."));
        } else if (orphans == 0) {
            gating.add(VerificationCheck.pass("Every customer_id resolves to a customer", "0 orphans",
                    "No order points at a customer row that does not exist."));
        } else {
            gating.add(VerificationCheck.fail("Every customer_id resolves to a customer",
                    count(orphans) + " orphans",
                    "Adding the foreign key in V3 would fail on these rows."));
        }

        if (!current.bothRepresentationsPresent()) {
            gating.add(VerificationCheck.skipped("Old and new representations agree",
                    "The legacy column is gone, so there is nothing left to compare against."));
        } else if (disagreements == 0) {
            gating.add(VerificationCheck.pass("Old and new representations agree", "0 mismatches",
                    "For every migrated row, customers.name still matches the original text."));
        } else {
            gating.add(VerificationCheck.fail("Old and new representations agree",
                    count(disagreements) + " mismatches",
                    "The backfill mapped these rows to the wrong customer. Reading through the join would "
                            + "show a different name than reading the legacy column."));
        }

        // --- progress: where in the seven phases this database is -------------
        progress.add(customers > 0
                ? VerificationCheck.info("Customers extracted", count(customers) + " rows",
                        "Names that used to be repeated on every order now exist once each.")
                : VerificationCheck.info("Customers extracted", "0 rows",
                        "No customer rows yet. The backfill creates them as it goes."));

        progress.add(current.customerForeignKey()
                ? VerificationCheck.info("Foreign key enforced", "fk_orders_customer",
                        "The database now refuses an order pointing at a missing customer.")
                : VerificationCheck.info("Foreign key enforced", "not yet",
                        "Applied by V3, which is safe to run only once the checks above pass."));

        progress.add(current.customerIdColumn() && !current.customerIdNullable()
                ? VerificationCheck.info("customer_id is NOT NULL", "enforced",
                        "The new column is now mandatory - the schema itself guarantees it.")
                : VerificationCheck.info("customer_id is NOT NULL", "still nullable",
                        "Applied by V3. Until then, nothing stops a NULL from reappearing."));

        if (!current.customerNameColumn()) {
            progress.add(VerificationCheck.info("Legacy column", "dropped",
                    "V4 has run. orders.customer_name no longer exists and the migration is complete."));
        } else {
            progress.add(VerificationCheck.info("Legacy column",
                    current.customerNameNullable() ? "present, nullable" : "present, NOT NULL",
                    current.customerNameNullable()
                            ? "Released by V3, so dual-write can be switched off whenever you are ready."
                            : "Still mandatory, so dual-write cannot be switched off yet."));
        }

        boolean anyFailure = gating.stream().anyMatch(check -> "FAIL".equals(check.status()));
        String overall = anyFailure ? "FAILED" : "SUCCESS";
        String summary = anyFailure
                ? "Verification failed. " + count(pending) + " of " + count(total)
                        + " order(s) are not ready. Reads stay on the legacy column."
                : count(migrated) + " of " + count(total) + " order(s) resolve to one of "
                        + count(customers) + " customer(s), with no orphans and no mismatches. "
                        + "Safe to flip GREEN's reads to the new column.";

        log.info("Verification {}: total={} migrated={} pending={} orphans={} mismatches={}",
                overall, total, migrated, pending, orphans, disagreements);

        return new VerificationReport(
                overall,
                summary,
                !anyFailure,
                total,
                migrated,
                pending,
                customers,
                current.schemaVersion(),
                gating,
                progress,
                Instant.now().toString());
    }

    private static String count(long value) {
        return String.format("%,d", value);
    }
}
