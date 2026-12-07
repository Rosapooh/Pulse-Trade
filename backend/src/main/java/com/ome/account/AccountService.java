package com.ome.account;

import com.ome.api.dto.AccountResponse;
import com.ome.domain.Instrument;
import com.ome.marketdata.ReferencePrice;
import com.ome.marketdata.ReferencePriceService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An account's portfolio, valued in USD at live reference prices.
 *
 * <p><b>Trading P&L</b> = value now − value of everything put in (starting balances plus
 * deposits) at today's prices. Valuing both at the same prices removes plain market moves of
 * deposited coins, so it shows only what the user's trades gained or lost.
 */
public class AccountService {

    private static final String QUOTE = "USD";

    private final AccountLedger ledger;
    private final ReferencePriceService referencePrices;

    public AccountService(AccountLedger ledger, ReferencePriceService referencePrices) {
        this.ledger = ledger;
        this.referencePrices = referencePrices;
    }

    public AccountResponse account(String accountId) {
        List<AccountResponse.Balance> balances = new ArrayList<>();
        BigDecimal totalValue = BigDecimal.ZERO;
        for (String asset : ledger.assets(accountId)) {
            BigDecimal total = ledger.total(accountId, asset);
            BigDecimal held = ledger.held(accountId, asset);
            BigDecimal price = priceUsd(asset);
            BigDecimal value = price == null ? null : usd(total.multiply(price));
            if (value != null) {
                totalValue = totalValue.add(value);
            }
            balances.add(new AccountResponse.Balance(asset, Instrument.normalize(total),
                    Instrument.normalize(total.subtract(held)), Instrument.normalize(held),
                    price == null ? null : Instrument.normalize(price), value));
        }
        Map<String, BigDecimal> putIn = new HashMap<>(ledger.startingBalances());
        ledger.deposited(accountId).forEach((asset, amount) -> putIn.merge(asset, amount, BigDecimal::add));
        BigDecimal startingValue = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal> e : putIn.entrySet()) {
            BigDecimal price = priceUsd(e.getKey());
            if (price != null) {
                startingValue = startingValue.add(usd(e.getValue().multiply(price)));
            }
        }
        return new AccountResponse(accountId, balances, usd(totalValue), usd(startingValue), usd(totalValue.subtract(startingValue)));
    }

    private BigDecimal priceUsd(String asset) {
        if (QUOTE.equals(asset)) {
            return BigDecimal.ONE;
        }
        return referencePrices.current(asset + "-" + QUOTE).map(ReferencePrice::price).orElse(null);
    }

    private static BigDecimal usd(BigDecimal value) {
        return Instrument.normalize(value.setScale(2, RoundingMode.HALF_EVEN));
    }
}
