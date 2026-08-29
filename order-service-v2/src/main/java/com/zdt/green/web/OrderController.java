package com.zdt.green.web;

import com.zdt.green.migration.MigrationFlags;
import com.zdt.green.order.OrderDao;
import com.zdt.green.order.OrderRecord;
import com.zdt.green.order.OrderService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class OrderController {

    private final OrderService orderService;
    private final OrderDao dao;
    private final MigrationFlags flags;

    public OrderController(OrderService orderService, OrderDao dao, MigrationFlags flags) {
        this.orderService = orderService;
        this.dao = dao;
        this.flags = flags;
    }

    @PostMapping("/orders")
    public ResponseEntity<OrderResponse> create(@Valid @RequestBody CreateOrderRequest request) {
        OrderRecord saved = orderService.create(
                request.customerName(), request.customerId(), request.amount(), request.status());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(OrderResponse.of(saved, flags.getReadSource()));
    }

    @GetMapping("/orders")
    public List<OrderResponse> latest(@RequestParam(defaultValue = "25") int limit) {
        return orderService.latest(limit).stream()
                .map(record -> OrderResponse.of(record, flags.getReadSource()))
                .toList();
    }

    @GetMapping("/orders/{id}")
    public ResponseEntity<OrderResponse> byId(@PathVariable long id) {
        return orderService.findById(id)
                .map(record -> OrderResponse.of(record, flags.getReadSource()))
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        long total = dao.countOrders();
        long migrated = dao.countMigrated();
        long pending = dao.countPendingBackfill();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("servedBy", "GREEN v2");
        body.put("totalOrders", total);
        body.put("ordersWithCustomerId", migrated);
        body.put("ordersWithoutCustomerId", pending);
        body.put("customers", dao.countCustomers());
        body.put("percentMigrated", total == 0 ? 100.0 : Math.round(migrated * 10000.0 / total) / 100.0);
        return body;
    }
}
