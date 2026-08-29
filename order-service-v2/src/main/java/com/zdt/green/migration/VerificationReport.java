package com.zdt.green.migration;

import java.util.List;

/**
 * The answer to "may we read from the new column yet". {@code safeToCutOver} is false if any
 * gating check failed, and no amount of the other checks passing can override it.
 */
public record VerificationReport(
        String overall,
        String summary,
        boolean safeToCutOver,
        long totalOrders,
        long ordersWithCustomerId,
        long ordersWithoutCustomerId,
        long customers,
        String schemaVersion,
        List<VerificationCheck> gatingChecks,
        List<VerificationCheck> progressChecks,
        String generatedAt
) {

    /**
     * @param status PASS, FAIL or INFO
     * @param value  the number the check is asserting about, for the dashboard
     */
    public record VerificationCheck(String name, String status, String value, String detail) {

        public static VerificationCheck pass(String name, String value, String detail) {
            return new VerificationCheck(name, "PASS", value, detail);
        }

        public static VerificationCheck fail(String name, String value, String detail) {
            return new VerificationCheck(name, "FAIL", value, detail);
        }

        public static VerificationCheck info(String name, String value, String detail) {
            return new VerificationCheck(name, "INFO", value, detail);
        }

        public static VerificationCheck skipped(String name, String detail) {
            return new VerificationCheck(name, "SKIPPED", "-", detail);
        }
    }
}
