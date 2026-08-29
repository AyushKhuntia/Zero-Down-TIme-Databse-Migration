package com.zdt.blue.web;

import com.zdt.blue.domain.Order;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record OrderResponse(
        Long id,
        String customerName,
        BigDecimal amount,
        String status,
        LocalDateTime createdAt,
        String servedBy
) {
    public static OrderResponse of(Order order) {
        return new OrderResponse(
                order.getId(),
                order.getCustomerName(),
                order.getAmount(),
                order.getStatus(),
                order.getCreatedAt(),
                "BLUE v1"
        );
    }
}
