package com.zdt.green.web;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * v2 accepts both shapes of request: the v1 body, which names the customer, and
 * the new one, which references a customer id. Old clients keep working unchanged -
 * a migration that forces every caller to change on cutover day is not zero
 * downtime, it is downtime somebody else absorbs.
 */
public record CreateOrderRequest(

        @Size(max = 200, message = "customerName must be at most 200 characters")
        String customerName,

        Long customerId,

        @NotNull(message = "amount is required")
        @DecimalMin(value = "0.01", message = "amount must be greater than zero")
        BigDecimal amount,

        String status
) {
}
