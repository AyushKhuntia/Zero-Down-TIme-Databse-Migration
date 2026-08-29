package com.zdt.blue.web;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * What a client sends to v1: a name, not an id. Clients of the old API keep
 * sending exactly this after the migration, which is why v2 has to accept it too.
 */
public record CreateOrderRequest(

        @NotBlank(message = "customerName is required")
        @Size(max = 200, message = "customerName must be at most 200 characters")
        String customerName,

        @NotNull(message = "amount is required")
        @DecimalMin(value = "0.01", message = "amount must be greater than zero")
        BigDecimal amount,

        String status
) {
}
