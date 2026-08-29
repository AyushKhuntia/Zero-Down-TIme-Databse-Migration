package com.zdt.green.web;

import com.zdt.green.domain.Customer;
import com.zdt.green.domain.CustomerRepository;
import com.zdt.green.migration.BackfillService;
import com.zdt.green.migration.BackfillStatus;
import com.zdt.green.migration.MigrationFlags;
import com.zdt.green.migration.MigrationStateException;
import com.zdt.green.migration.MigrationVerificationService;
import com.zdt.green.migration.PhaseDetector;
import com.zdt.green.migration.ReadSource;
import com.zdt.green.migration.SchemaInspector;
import com.zdt.green.migration.SchemaSnapshot;
import com.zdt.green.migration.VerificationReport;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The migration controls. Every step of the cutover that is not a Flyway command
 * lives here, and every one of them takes effect on a running process.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final SchemaInspector schema;
    private final MigrationFlags flags;
    private final BackfillService backfill;
    private final MigrationVerificationService verification;
    private final PhaseDetector phaseDetector;
    private final CustomerRepository customerRepository;

    public AdminController(SchemaInspector schema, MigrationFlags flags, BackfillService backfill,
                           MigrationVerificationService verification, PhaseDetector phaseDetector,
                           CustomerRepository customerRepository) {
        this.schema = schema;
        this.flags = flags;
        this.backfill = backfill;
        this.verification = verification;
        this.phaseDetector = phaseDetector;
        this.customerRepository = customerRepository;
    }

    // --- what the database looks like right now -----------------------------

    @GetMapping("/schema")
    public SchemaSnapshot schema() {
        return schema.snapshot();
    }

    @PostMapping("/schema/refresh")
    public SchemaSnapshot refreshSchema() {
        return schema.refresh();
    }

    @GetMapping("/phase")
    public Map<String, Object> phase() {
        return phaseDetector.describe();
    }

    // --- runtime switches ---------------------------------------------------

    public record UpdateFlagsRequest(Boolean dualWriteEnabled, String readSource) {
    }

    @GetMapping("/flags")
    public Map<String, Object> flags() {
        Map<String, Object> body = new LinkedHashMap<>(flags.asMap());
        body.put("legacyColumnPresent", schema.snapshot().customerNameColumn());
        body.put("legacyColumnNullable", schema.snapshot().customerNameNullable());
        return body;
    }

    @PostMapping("/flags")
    public Map<String, Object> updateFlags(@RequestBody UpdateFlagsRequest request) {
        if (request.dualWriteEnabled() != null) {
            if (!request.dualWriteEnabled()) {
                SchemaSnapshot current = schema.refresh();
                if (current.customerNameColumn() && !current.customerNameNullable()) {
                    throw new MigrationStateException(
                            "Cannot switch dual-write off while orders.customer_name is NOT NULL - every "
                                    + "INSERT would immediately start failing.",
                            "Apply V3 first: mvn -pl db-migrations flyway:migrate -Dflyway.target=3");
                }
            }
            flags.setDualWriteEnabled(request.dualWriteEnabled());
        }
        if (request.readSource() != null && !request.readSource().isBlank()) {
            ReadSource requested;
            try {
                requested = ReadSource.valueOf(request.readSource().trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new MigrationStateException(
                        "Unknown readSource '" + request.readSource() + "'.",
                        "Use LEGACY (read orders.customer_name) or NEW (read customers.name).");
            }
            // Reading from the new column is the cutover that has to be earned. While
            // any order still lacks a customer_id, a NEW read resolves the join to
            // nothing and returns a blank customer - not an error, which is worse,
            // because it is silent. Note what is NOT gated: moving production traffic
            // to GREEN, because GREEN reads LEGACY until this very flip. This flag,
            // not the Nginx switch, is the moment the verification gate protects.
            if (requested == ReadSource.NEW
                    && flags.getReadSource() != ReadSource.NEW
                    && !verification.verify().safeToCutOver()) {
                throw new MigrationStateException(
                        "Cannot read from customers.name yet: verification has not passed, so some "
                                + "orders would resolve to a blank customer.",
                        "Finish the backfill until GET /api/admin/verify reports safeToCutOver, "
                                + "then switch reads to NEW.");
            }
            flags.setReadSource(requested);
        }
        return flags();
    }

    // --- the backfill -------------------------------------------------------

    @PostMapping("/backfill/start")
    public BackfillStatus startBackfill(@RequestParam(required = false) Integer batchSize,
                                        @RequestParam(required = false) Long throttleMs) {
        return backfill.start(batchSize, throttleMs);
    }

    @GetMapping("/backfill/status")
    public BackfillStatus backfillStatus() {
        return backfill.status();
    }

    @PostMapping("/backfill/stop")
    public BackfillStatus stopBackfill() {
        return backfill.stop();
    }

    // --- the gate before the cutover ---------------------------------------

    @GetMapping("/verify")
    public VerificationReport verify() {
        return verification.verify();
    }

    // --- the payoff: customers now exist as rows ---------------------------

    @GetMapping("/customers")
    public List<Map<String, Object>> customers() {
        return customerRepository.findTop100ByOrderByIdDesc().stream().map(AdminController::toMap).toList();
    }

    private static Map<String, Object> toMap(Customer customer) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", customer.getId());
        body.put("name", customer.getName());
        body.put("email", customer.getEmail());
        body.put("createdAt", customer.getCreatedAt());
        return body;
    }
}
