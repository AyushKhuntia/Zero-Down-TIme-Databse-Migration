package com.zdt.green.migration;

import com.zdt.green.order.OrderDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Migrates the rows that already existed, in batches, on a background thread.
 *
 * <p>The thing a backfill has to answer is "what happens to the data written
 * before the new column existed", and the thing it must not do is answer it with
 * {@code findAll()}. A million-row result set is an out-of-memory error; a
 * million-row transaction is a lock storm and a WAL that cannot be recycled. So
 * this walks the table in id order, commits every batch, and can be stopped and
 * restarted at any point because progress is recorded in the data itself - a row
 * with a customer_id is a row already done.
 *
 * <p>It also runs <em>while</em> traffic continues. New orders arriving during the
 * scan already have their customer_id from the dual write, so the backfill and the
 * live write path cover the two halves of the table without coordinating.
 */
@Service
public class BackfillService {

    public enum State {IDLE, RUNNING, COMPLETED, STOPPED, FAILED}

    private static final Logger log = LoggerFactory.getLogger(BackfillService.class);

    private final BackfillBatchProcessor processor;
    private final OrderDao dao;
    private final SchemaInspector schema;
    private final int defaultBatchSize;
    private final long defaultThrottleMs;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "backfill-worker");
        thread.setDaemon(true);
        return thread;
    });

    private final AtomicLong processed = new AtomicLong();
    private final AtomicLong skipped = new AtomicLong();
    private final AtomicLong batches = new AtomicLong();

    private volatile State state = State.IDLE;
    private volatile String message = "The backfill has not been started.";
    private volatile boolean stopRequested;
    private volatile int batchSize;
    private volatile long throttleMs;
    private volatile long pendingAtStart;
    private volatile Instant startedAt;
    private volatile Instant finishedAt;

    public BackfillService(BackfillBatchProcessor processor, OrderDao dao, SchemaInspector schema,
                           @Value("${migration.backfill.batch-size:1000}") int defaultBatchSize,
                           @Value("${migration.backfill.throttle-ms:25}") long defaultThrottleMs) {
        this.processor = processor;
        this.dao = dao;
        this.schema = schema;
        this.defaultBatchSize = defaultBatchSize;
        this.defaultThrottleMs = defaultThrottleMs;
        this.batchSize = defaultBatchSize;
        this.throttleMs = defaultThrottleMs;
    }

    public synchronized BackfillStatus start(Integer requestedBatchSize, Long requestedThrottleMs) {
        if (state == State.RUNNING) {
            throw new MigrationStateException(
                    "A backfill is already running.",
                    "Watch GET /api/admin/backfill/status, or stop it with POST /api/admin/backfill/stop.");
        }

        SchemaSnapshot current = schema.refresh();
        if (!current.customerIdColumn()) {
            throw new MigrationStateException(
                    "orders.customer_id does not exist yet, so there is nowhere to backfill into.",
                    "Apply the expand migration first: mvn -pl db-migrations flyway:migrate -Dflyway.target=2");
        }
        if (!current.customerNameColumn()) {
            throw new MigrationStateException(
                    "orders.customer_name has already been dropped, so there is no name left to migrate from.",
                    "Nothing to do - this database has already been contracted.");
        }

        this.batchSize = clamp(requestedBatchSize == null ? defaultBatchSize : requestedBatchSize, 1, 50_000);
        this.throttleMs = clamp(requestedThrottleMs == null ? defaultThrottleMs : requestedThrottleMs, 0, 5_000);
        processed.set(0);
        skipped.set(0);
        batches.set(0);
        stopRequested = false;
        startedAt = Instant.now();
        finishedAt = null;
        pendingAtStart = dao.countPendingBackfill();

        if (pendingAtStart == 0) {
            state = State.COMPLETED;
            finishedAt = Instant.now();
            message = "Every order already has a customer_id. Nothing to migrate.";
            return status();
        }

        state = State.RUNNING;
        message = "Migrating " + pendingAtStart + " row(s) in batches of " + batchSize + ".";
        log.info("Backfill started: {} pending rows, batch size {}, throttle {}ms",
                pendingAtStart, batchSize, throttleMs);
        executor.submit(this::run);
        return status();
    }

    public BackfillStatus stop() {
        if (state == State.RUNNING) {
            stopRequested = true;
            message = "Stopping after the current batch commits.";
            log.info("Backfill stop requested");
        }
        return status();
    }

    private void run() {
        long cursor = 0L;
        try {
            while (!stopRequested) {
                BackfillBatchProcessor.BatchResult result = processor.processBatch(cursor, batchSize);

                if (result.scanned() == 0) {
                    state = State.COMPLETED;
                    message = "Backfill complete: " + processed.get() + " row(s) migrated in "
                            + batches.get() + " batch(es).";
                    log.info(message);
                    break;
                }

                cursor = result.lastId();
                processed.addAndGet(result.updated());
                skipped.addAndGet(result.skipped());
                long batchNumber = batches.incrementAndGet();

                if (batchNumber % 25 == 0) {
                    log.info("Backfill progress: {} row(s) migrated, cursor at id {}", processed.get(), cursor);
                }

                if (throttleMs > 0) {
                    Thread.sleep(throttleMs);
                }
            }

            if (stopRequested && state == State.RUNNING) {
                state = State.STOPPED;
                message = "Stopped after " + processed.get() + " row(s). Starting again resumes from the "
                        + "first row that still has no customer_id - no work is repeated.";
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            state = State.STOPPED;
            message = "Backfill thread was interrupted.";
        } catch (RuntimeException failure) {
            state = State.FAILED;
            message = "Backfill failed: " + failure.getMessage()
                    + " - already-committed batches are kept, so a restart resumes rather than redoes.";
            log.error("Backfill failed", failure);
        } finally {
            finishedAt = Instant.now();
        }
    }

    public BackfillStatus status() {
        long done = processed.get();
        long skippedRows = skipped.get();
        long remaining = remainingSafely();

        Instant started = startedAt;
        Instant finished = finishedAt;
        double elapsedSeconds = started == null
                ? 0.0
                : Duration.between(started, finished == null ? Instant.now() : finished).toMillis() / 1000.0;

        double rate = elapsedSeconds > 0.05 ? done / elapsedSeconds : 0.0;
        double percent;
        if (pendingAtStart <= 0) {
            percent = state == State.COMPLETED ? 100.0 : 0.0;
        } else {
            percent = Math.min(100.0, (done + skippedRows) * 100.0 / pendingAtStart);
        }
        Long eta = (state == State.RUNNING && rate > 1.0 && remaining > 0)
                ? (long) Math.ceil(remaining / rate)
                : null;

        return new BackfillStatus(
                state.name(),
                message,
                batchSize,
                throttleMs,
                pendingAtStart,
                done,
                skippedRows,
                batches.get(),
                remaining,
                round(percent),
                round(rate),
                eta,
                started == null ? null : (long) Math.floor(elapsedSeconds),
                started == null ? null : started.toString(),
                finished == null ? null : finished.toString());
    }

    private long remainingSafely() {
        try {
            return dao.countPendingBackfill();
        } catch (RuntimeException ex) {
            return -1L;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
