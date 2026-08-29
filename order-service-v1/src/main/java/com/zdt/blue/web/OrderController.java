package com.zdt.blue.web;

import com.zdt.blue.domain.Order;
import com.zdt.blue.service.OrderService;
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

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping("/orders")
    public ResponseEntity<OrderResponse> create(@Valid @RequestBody CreateOrderRequest request) {
        Order saved = orderService.create(request.customerName(), request.amount(), request.status());
        return ResponseEntity.status(HttpStatus.CREATED).body(OrderResponse.of(saved));
    }

    @GetMapping("/orders")
    public List<OrderResponse> latest(@RequestParam(defaultValue = "25") int limit) {
        return orderService.latest(limit).stream().map(OrderResponse::of).toList();
    }

    @GetMapping("/orders/{id}")
    public ResponseEntity<OrderResponse> byId(@PathVariable long id) {
        return orderService.findById(id)
                .map(OrderResponse::of)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        return Map.of(
                "servedBy", "BLUE v1",
                "totalOrders", orderService.countOrders(),
                "distinctCustomerNames", orderService.countDistinctCustomerNames(),
                "note", "v1 can only count distinct strings - it has no customers table to join"
        );
    }
}
