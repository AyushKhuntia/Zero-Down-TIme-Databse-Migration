package com.zdt.blue.service;

import com.zdt.blue.domain.Order;
import com.zdt.blue.domain.OrderRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
public class OrderService {

    private final OrderRepository repository;

    public OrderService(OrderRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public Order create(String customerName, BigDecimal amount, String status) {
        Order order = new Order();
        order.setCustomerName(customerName.trim());
        order.setAmount(amount);
        order.setStatus(status == null || status.isBlank() ? "NEW" : status.trim().toUpperCase());
        order.setCreatedAt(LocalDateTime.now());
        return repository.save(order);
    }

    @Transactional(readOnly = true)
    public List<Order> latest(int limit) {
        int size = Math.min(Math.max(limit, 1), 200);
        return repository.findAllByOrderByIdDesc(PageRequest.of(0, size)).getContent();
    }

    @Transactional(readOnly = true)
    public Optional<Order> findById(long id) {
        return repository.findById(id);
    }

    @Transactional(readOnly = true)
    public long countOrders() {
        return repository.count();
    }

    @Transactional(readOnly = true)
    public long countDistinctCustomerNames() {
        return repository.countDistinctCustomerNames();
    }
}
