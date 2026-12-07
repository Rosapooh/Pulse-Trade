package com.ome.account;

import com.ome.engine.MatchResult;
import com.ome.engine.event.EngineEvent;
import com.ome.engine.event.OrderAcceptedEvent;
import com.ome.engine.event.OrderCancelledEvent;
import com.ome.engine.event.OrderFilledEvent;
import com.ome.sequencer.EngineListener;
import com.ome.sequencer.OrderCommand;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Pushes the latest portfolio to each account whose balances or holds changed, at
 * /user/queue/account. Runs after {@link AccountLedger}.
 */
public class AccountPublisher implements EngineListener {

    public static final String ACCOUNT_QUEUE = "/queue/account";

    private final SimpMessageSendingOperations messaging;
    private final AccountService accounts;
    private final AccountLedger ledger;

    public AccountPublisher(SimpMessageSendingOperations messaging, AccountService accounts, AccountLedger ledger) {
        this.messaging = messaging;
        this.accounts = accounts;
        this.ledger = ledger;
    }

    @Override
    public void onProcessed(OrderCommand command, MatchResult result) {
        Set<String> affected = new LinkedHashSet<>();
        for (EngineEvent event : result.events()) {
            switch (event) {
                case OrderAcceptedEvent e -> affected.add(e.accountId());
                case OrderFilledEvent e -> affected.add(e.accountId());
                case OrderCancelledEvent e -> affected.add(e.accountId());
                default -> { }
            }
        }
        for (String account : affected) {
            if (!ledger.isUnlimited(account)) {
                messaging.convertAndSendToUser(account, ACCOUNT_QUEUE, accounts.account(account));
            }
        }
    }
}
