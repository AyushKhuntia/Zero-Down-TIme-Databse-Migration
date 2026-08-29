package com.zdt.green.order;

import com.zdt.green.migration.CustomerResolver;
import com.zdt.green.migration.MigrationFlags;
import com.zdt.green.migration.MigrationStateException;
import com.zdt.green.migration.SchemaInspector;
import com.zdt.green.migration.SchemaSnapshot;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
public class OrderService {

    private final OrderDao dao;
    private final CustomerResolver customerResolver;
    private final SchemaInspector schema;
    private final MigrationFlags flags;

    public OrderService(OrderDao dao, CustomerResolver customerResolver, SchemaInspector schema,
                        MigrationFlags flags) {
        this.dao = dao;
        this.customerResolver = customerResolver;
        this.schema = schema;
        this.flags = flags;
    }

    /**
     * Accepts the v1 request shape - a customer name - and writes whatever the
     * current schema supports.
     *
     * <p>The customer row and the order row are created in one transaction. If the
     * order fails, the customer it invented is rolled back with it, so a failed
     * request cannot leave a customer nobody ordered anything for.
     */
    @Transactional
    public OrderRecord create(String rawCustomerName, Long providedCustomerId, BigDecimal amount, String rawStatus) {
        SchemaSnapshot current = schema.snapshot();
        String customerName = rawCustomerName == null ? null : rawCustomerName.trim();
        String status = rawStatus == null || rawStatus.isBlank() ? "NEW" : rawStatus.trim().toUpperCase();

        Long customerId = providedCustomerId;
        if (current.customerIdColumn() && customerId == null && customerName != null && !customerName.isEmpty()) {
            customerId = customerResolver.resolve(customerName);
        }

        guardWritePath(current, customerName, customerId);

        long id = dao.insert(customerName, customerId, amount, status, LocalDateTime.now());
        return dao.findById(id).orElseThrow(
                () -> new IllegalStateException("Order " + id + " vanished immediately after insert"));
    }

    /**
     * Refuses writes that the database is going to reject anyway, with an
     * explanation of the missing migration step instead of a constraint violation
     * stack trace. Each branch here is a real ordering mistake someone makes once.
     */
    private void guardWritePath(SchemaSnapshot current, String customerName, Long customerId) {
        boolean haveName = customerName != null && !customerName.isEmpty();

        if (current.customerNameColumn() && !flags.isDualWriteEnabled() && !current.customerNameNullable()) {
            throw new MigrationStateException(
                    "Dual-write is off but orders.customer_name is still NOT NULL, so an INSERT that omits it "
                            + "would be rejected.",
                    "Run the V3 enforce migration (it drops NOT NULL from customer_name), or switch dual-write "
                            + "back on.");
        }

        if (current.customerIdColumn() && customerId == null && !current.customerIdNullable()) {
            throw new MigrationStateException(
                    "orders.customer_id is NOT NULL and this request produced no customer id.",
                    "Send a customerName that can be resolved to a customer, or send customerId directly.");
        }

        if (!current.customerNameColumn() && customerId == null) {
            throw new MigrationStateException(
                    "The contract migration has run, so customer_id is the only place a customer can be "
                            + "recorded - and this request produced none.",
                    "Send a non-empty customerName so a customer row can be created, or send customerId.");
        }

        if (!haveName && customerId == null) {
            throw new MigrationStateException(
                    "An order needs a customer: either customerName or customerId.",
                    "Include customerName in the request body.");
        }
    }

    @Transactional(readOnly = true)
    public List<OrderRecord> latest(int limit) {
        return dao.latest(limit);
    }

    @Transactional(readOnly = true)
    public Optional<OrderRecord> findById(long id) {
        return dao.findById(id);
    }
}
