package com.zdt.green.migration;

/**
 * A point-in-time view of the backfill job, safe to serialise while the job runs.
 *
 * @param pendingAtStart how many rows needed a customer_id when the job began
 * @param skipped        rows with no name to migrate; these will never succeed
 * @param remaining      recounted from the database, not inferred from counters
 */
public record BackfillStatus(
        String state,
        String message,
        int batchSize,
        long throttleMs,
        long pendingAtStart,
        long processed,
        long skipped,
        long batches,
        long remaining,
        double percentComplete,
        double rowsPerSecond,
        Long etaSeconds,
        Long elapsedSeconds,
        String startedAt,
        String finishedAt
) {
}
