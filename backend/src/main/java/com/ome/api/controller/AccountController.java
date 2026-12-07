package com.ome.api.controller;

import com.ome.account.AccountService;
import com.ome.account.DepositService;
import com.ome.api.dto.DepositRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import java.util.List;
import com.ome.api.dto.AccountResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's balances and portfolio value. */
@RestController
@RequestMapping("/api/account")
public class AccountController {

    private final AccountService accounts;
    private final DepositService deposits;

    public AccountController(AccountService accounts, DepositService deposits) {
        this.accounts = accounts;
        this.deposits = deposits;
    }

    @GetMapping
    public AccountResponse account(@AuthenticationPrincipal Jwt user) {
        return accounts.account(user.getSubject());
    }

    /** Adds virtual funds (paper trading) and returns the updated portfolio. */
    @PostMapping("/deposits")
    public AccountResponse deposit(@AuthenticationPrincipal Jwt user, @Valid @RequestBody DepositRequest request) {
        return deposits.deposit(user.getSubject(), request.asset(), request.amount());
    }

    /** Assets that can be deposited: USD and each listed market's coin. */
    @GetMapping("/deposit-assets")
    public List<String> depositAssets() {
        return deposits.assets();
    }
}
