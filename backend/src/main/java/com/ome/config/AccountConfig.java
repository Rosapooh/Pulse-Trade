package com.ome.config;

import com.ome.account.AccountLedger;
import com.ome.account.AccountPublisher;
import com.ome.account.AccountService;
import com.ome.account.DepositService;
import com.ome.persistence.DepositRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Clock;
import com.ome.domain.InstrumentRegistry;
import com.ome.marketdata.ReferencePriceService;
import com.ome.store.OrderStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

import java.util.HashSet;
import java.util.Set;

/** Trader balances, held funds and portfolio valuation. */
@Configuration
public class AccountConfig {

    @Bean
    public AccountLedger accountLedger(InstrumentRegistry instruments, OrderStore orderStore, OmeProperties properties) {
        Set<String> unlimited = new HashSet<>(properties.accounts().unlimited());
        unlimited.add(properties.marketMaker().account()); // the house liquidity is never balance-checked
        return new AccountLedger(instruments, orderStore, properties.accounts().startingBalances(), unlimited);
    }

    @Bean
    public AccountService accountService(AccountLedger ledger, ReferencePriceService referencePrices) {
        return new AccountService(ledger, referencePrices);
    }

    @Bean
    public DepositRepository depositRepository(JdbcTemplate jdbc) {
        return new DepositRepository(jdbc);
    }

    @Bean
    public DepositService depositService(AccountLedger ledger, DepositRepository deposits, AccountService accounts,
                                         ReferencePriceService referencePrices, SimpMessageSendingOperations messaging,
                                         InstrumentRegistry instruments, OmeProperties properties, Clock clock) {
        return new DepositService(ledger, deposits, accounts, referencePrices, messaging, instruments,
                properties.accounts().maxDepositUsd(), clock);
    }

    @Bean
    public AccountPublisher accountPublisher(SimpMessageSendingOperations messaging, AccountService accounts,
                                             AccountLedger ledger) {
        return new AccountPublisher(messaging, accounts, ledger);
    }
}
