package com.ome.security;

import com.ome.api.dto.TokenResponse;
import com.ome.exception.ErrorCode;
import com.ome.exception.RegistrationRejectedException;
import com.ome.exception.TooManyRequestsException;
import com.ome.exception.ValidationError;
import com.ome.persistence.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Self-service accounts, so anyone with the link can trade (with virtual funds):
 * <ul>
 *   <li>{@link #register}: choose a username and password;</li>
 *   <li>{@link #guest}: one click, a random {@code guest-xxxxxx} account with a random password
 *       that the browser keeps, so a returning visitor gets the same portfolio.</li>
 * </ul>
 * Abuse limits: sign-ups per client IP and per hour overall. Reserved names (configured users,
 * unlimited accounts such as the market maker, "admin"…) can never be registered: an account
 * named like the market maker would otherwise trade without balance checks.
 */
public class RegistrationService {

    public static final String GUEST_PREFIX = "guest-";
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9_-]{2,19}");
    private static final Set<String> ALWAYS_RESERVED = Set.of("admin", "administrator", "root", "system", "support",
            "pulse", "pulsetrade", "market-maker", "marketmaker", "house", "exchange");
    private static final String GUEST_ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789";

    private final UserRepository users;
    private final AccountUserDetailsService userDetails;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService tokens;
    private final Set<String> reserved;
    private final RateLimiter perClient;
    private final RateLimiter overall;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public RegistrationService(UserRepository users, AccountUserDetailsService userDetails, PasswordEncoder passwordEncoder,
                               JwtTokenService tokens, Set<String> reserved, RateLimiter perClient, RateLimiter overall,
                               Clock clock) {
        this.users = users;
        this.userDetails = userDetails;
        this.passwordEncoder = passwordEncoder;
        this.tokens = tokens;
        this.reserved = reserved.stream().map(r -> r.toLowerCase(Locale.ROOT)).collect(java.util.stream.Collectors.toSet());
        this.perClient = perClient;
        this.overall = overall;
        this.clock = clock;
    }

    /** A new account with a chosen username; returns a token, so the user is signed in at once. */
    public TokenResponse register(String rawUsername, String password, String clientIp) {
        String username = rawUsername.trim().toLowerCase(Locale.ROOT);
        if (!USERNAME.matcher(username).matches()) {
            throw reject("username", ErrorCode.INVALID_USERNAME,
                    "Username must be 3–20 characters: letters, digits, \"_\" or \"-\"");
        }
        if (password.length() < 8 || password.length() > 72) {
            throw reject("password", ErrorCode.WEAK_PASSWORD, "Password must be 8–72 characters");
        }
        if (isReserved(username) || username.startsWith(GUEST_PREFIX)) {
            throw taken();
        }
        acquire(clientIp);
        if (!users.insert(username, passwordEncoder.encode(password), false, clock.instant())) {
            throw taken();
        }
        return tokens.tokenResponseFor(username);
    }

    /** A new guest account with a random name and password. */
    public GuestAccount guest(String clientIp) {
        acquire(clientIp);
        String password = randomPassword();
        String hash = passwordEncoder.encode(password);
        for (int attempt = 0; attempt < 5; attempt++) {
            String username = GUEST_PREFIX + randomSuffix();
            if (users.insert(username, hash, true, clock.instant())) {
                return new GuestAccount(username, password, tokens.tokenResponseFor(username));
            }
        }
        throw new IllegalStateException("Could not pick a free guest name");
    }

    public record GuestAccount(String username, String password, TokenResponse token) {
        @Override
        public String toString() {
            return "GuestAccount[username=" + username + ", password=***]";
        }
    }

    private boolean isReserved(String username) {
        return ALWAYS_RESERVED.contains(username) || reserved.contains(username) || userDetails.isConfigured(username);
    }

    private void acquire(String clientIp) {
        if (!overall.allowed("all") || !perClient.tryAcquire(clientIp)) {
            throw new TooManyRequestsException("Too many new accounts from here; try again later");
        }
        overall.record("all");
    }

    private String randomSuffix() {
        StringBuilder s = new StringBuilder(6);
        for (int i = 0; i < 6; i++) {
            s.append(GUEST_ALPHABET.charAt(random.nextInt(GUEST_ALPHABET.length())));
        }
        return s.toString();
    }

    private String randomPassword() {
        byte[] bytes = new byte[18];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static RegistrationRejectedException taken() {
        return reject("username", ErrorCode.USERNAME_TAKEN, "That username is taken");
    }

    private static RegistrationRejectedException reject(String field, ErrorCode code, String message) {
        return new RegistrationRejectedException(new ValidationError(field, code, message));
    }
}
