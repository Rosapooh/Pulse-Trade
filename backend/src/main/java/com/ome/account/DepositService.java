package com.ome.account;

import com.ome.api.dto.AccountResponse;
import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.exception.DepositRejectedException;
import com.ome.exception.ErrorCode;
import com.ome.exception.ValidationError;
import com.ome.marketdata.ReferencePrice;
import com.ome.marketdata.ReferencePriceService;
import com.ome.persistence.DepositRepository;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Virtual deposits (paper trading): accounts start empty and traders add the funds they want to
 * trade with. A deposit is stored first and only then credited, so a database failure never
 * leaves money that would vanish on restart.
 *
 * <p>Allowed assets are USD and the base coin of every listed market. Amounts must fit the
 * asset's precision (cents for USD, the market's lot size for coins), and a single deposit may
 * be worth at most {@code maxDepositUsd} at the live reference price.
 */
public class DepositService {

    private static final String QUOTE = "USD";
    private static final BigDecimal CENT = new BigDecimal("0.01");

    private final AccountLedger ledger;
    private final DepositRepository repository;
    private final AccountService accounts;
    private final ReferencePriceService referencePrices;
    private final SimpMessageSendingOperations messaging;
    private final BigDecimal maxDepositUsd;
    private final Clock clock;
    /** Asset → smallest unit it can be deposited in. */
    private final Map<String, BigDecimal> units = new LinkedHashMap<>();

    public DepositService(AccountLedger ledger, DepositRepository repository, AccountService accounts,
                          ReferencePriceService referencePrices, SimpMessageSendingOperations messaging,
                          InstrumentRegistry instruments, BigDecimal maxDepositUsd, Clock clock) {
        this.ledger = ledger;
        this.repository = repository;
        this.accounts = accounts;
        this.referencePrices = referencePrices;
        this.messaging = messaging;
        this.maxDepositUsd = maxDepositUsd;
        this.clock = clock;
        units.put(QUOTE, CENT);
        for (Instrument i : instruments.all()) {
            units.putIfAbsent(i.symbol().split("-")[0], i.lotSize());
        }
    }

    /** Assets that can be deposited: USD first, then each market's coin. */
    public List<String> assets() {
        return List.copyOf(units.keySet());
    }

    public AccountResponse deposit(String account, String rawAsset, BigDecimal amount) {
        String asset = rawAsset.trim().toUpperCase();
        BigDecimal unit = units.get(asset);
        if (unit == null || ledger.isUnlimited(account)) {
            throw reject(ErrorCode.UNKNOWN_ASSET, "asset", "Cannot deposit " + rawAsset + "; choose one of " + assets());
        }
        if (amount.signum() <= 0) {
            throw reject(ErrorCode.INVALID_QUANTITY, "amount", "Amount must be positive");
        }
        if (amount.remainder(unit).signum() != 0) {
            throw reject(ErrorCode.INVALID_LOT_SIZE, "amount",
                    asset + " amounts must be a multiple of " + unit.stripTrailingZeros().toPlainString());
        }
        BigDecimal price = QUOTE.equals(asset) ? BigDecimal.ONE
                : referencePrices.current(asset + "-" + QUOTE).map(ReferencePrice::price).orElse(null);
        if (price == null) {
            throw reject(ErrorCode.UNKNOWN_ASSET, "asset", "No price for " + asset + " yet; try again shortly");
        }
        if (amount.multiply(price).compareTo(maxDepositUsd) > 0) {
            throw reject(ErrorCode.MAX_DEPOSIT_EXCEEDED, "amount", "A single deposit can be worth at most "
                    + maxDepositUsd.stripTrailingZeros().toPlainString() + " USD");
        }
        repository.insert(account, asset, amount, clock.instant());
        ledger.deposit(account, asset, amount);
        AccountResponse response = accounts.account(account);
        messaging.convertAndSendToUser(account, AccountPublisher.ACCOUNT_QUEUE, response);
        return response;
    }

    private static DepositRejectedException reject(ErrorCode code, String field, String message) {
        return new DepositRejectedException(new ValidationError(field, code, message));
    }
}
