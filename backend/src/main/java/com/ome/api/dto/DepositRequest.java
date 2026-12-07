package com.ome.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/** Add virtual funds to the signed-in account, e.g. {"asset":"USD","amount":"25000"}. */
public record DepositRequest(@NotBlank String asset, @NotNull BigDecimal amount) {
}
