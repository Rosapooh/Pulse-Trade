package com.ome.api.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * GET /api/account and /user/queue/account: balances and portfolio value in USD.
 *
 * @param pnlUsd trading profit/loss: value now minus the starting balances valued at today's prices
 */
public record AccountResponse(String account, List<Balance> balances, BigDecimal totalValueUsd,
                              BigDecimal startingValueUsd, BigDecimal pnlUsd) {

    /**
     * @param held     reserved by open orders
     * @param priceUsd live reference price of the asset (1 for USD), null if unknown
     */
    public record Balance(String asset, BigDecimal total, BigDecimal available, BigDecimal held,
                          BigDecimal priceUsd, BigDecimal valueUsd) {
    }
}
