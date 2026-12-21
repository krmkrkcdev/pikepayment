package io.pikepayment.wallet.account;

import io.pikepayment.wallet.WalletProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

/** Users, their passwords and their sessions. */
@Service
public class Accounts {

    public static class EmailTakenException extends RuntimeException {
    }

    /** The same answer for an unknown email and a wrong password, so the answer does not tell which emails exist. */
    public static class BadCredentialsException extends RuntimeException {
    }

    public record Session(String token, User user, Duration ttl) {
    }

    private final JdbcTemplate jdbc;
    private final BCryptPasswordEncoder passwords;
    private final LoginThrottle throttle;
    private final Clock clock;
    private final Duration ttl;
    private final SecureRandom random = new SecureRandom();
    /** Checked when the email is unknown, so that such a login takes as long as one with a wrong password. */
    private final String dummyHash;

    public Accounts(JdbcTemplate jdbc, LoginThrottle throttle, Clock clock, WalletProperties properties) {
        this.jdbc = jdbc;
        this.passwords = new BCryptPasswordEncoder(properties.passwordHashStrength());
        this.throttle = throttle;
        this.clock = clock;
        this.ttl = properties.session().ttl();
        this.dummyHash = passwords.encode("not a password of anybody");
    }

    public Session signUp(String email, String name, String password) {
        User user = new User(UUID.randomUUID(), normalise(email), name.strip());
        try {
            jdbc.update("INSERT INTO app_user (id, email, name, password_hash) VALUES (?, ?, ?, ?)",
                    user.id(), user.email(), user.name(), passwords.encode(password));
        } catch (DuplicateKeyException e) {
            throw new EmailTakenException();
        }
        return open(user);
    }

    public Session logIn(String email, String password) {
        String normalised = normalise(email);
        throttle.check(normalised);
        List<String[]> rows = jdbc.query("SELECT id, email, name, password_hash FROM app_user WHERE email = ?",
                (rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)}, normalised);
        String hash = rows.isEmpty() ? dummyHash : rows.getFirst()[3];
        boolean matches = passwords.matches(password, hash);
        if (rows.isEmpty() || !matches) {
            throttle.failed(normalised);
            throw new BadCredentialsException();
        }
        throttle.succeeded(normalised);
        String[] row = rows.getFirst();
        return open(new User(UUID.fromString(row[0]), row[1], row[2]));
    }

    public void logOut(String token) {
        jdbc.update("DELETE FROM user_session WHERE token_hash = ?", (Object) hash(token));
    }

    public Optional<User> userOf(String token) {
        return jdbc.query("""
                SELECT u.id, u.email, u.name FROM user_session s JOIN app_user u ON u.id = s.user_id
                WHERE s.token_hash = ? AND s.expires_at > ?""",
                (rs, n) -> new User(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)),
                hash(token), Timestamp.from(clock.instant())).stream().findFirst();
    }

    public Optional<User> byEmail(String email) {
        return jdbc.query("SELECT id, email, name FROM app_user WHERE email = ?",
                (rs, n) -> new User(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)), normalise(email)).stream().findFirst();
    }

    public Optional<User> byId(UUID id) {
        return jdbc.query("SELECT id, email, name FROM app_user WHERE id = ?",
                (rs, n) -> new User(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)), id).stream().findFirst();
    }

    @Scheduled(fixedDelay = 1, timeUnit = java.util.concurrent.TimeUnit.HOURS)
    void forgetExpiredSessions() {
        jdbc.update("DELETE FROM user_session WHERE expires_at <= ?", Timestamp.from(clock.instant()));
    }

    /** 32 random bytes: the token itself is the secret, so it only travels in the cookie and only its hash is stored. */
    private Session open(User user) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.update("INSERT INTO user_session (token_hash, user_id, expires_at) VALUES (?, ?, ?)",
                hash(token), user.id(), Timestamp.from(clock.instant().plus(ttl)));
        return new Session(token, user, ttl);
    }

    static String normalise(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
