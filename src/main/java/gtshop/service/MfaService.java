package gtshop.service;

import gtshop.model.UserProfile;
import gtshop.security.SecretBox;
import gtshop.security.Totp;
import gtshop.web.ApiException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Autentificare in doi pasi cu TOTP si coduri de recuperare. Operatiile care modifica starea
 * sau consuma un cod se executa sub blocarea contului, astfel incat un cod nu poate fi folosit
 * de doua ori prin cereri simultane.
 */
@Service
public class MfaService {
    public static final int RECOVERY_CODES = 10;
    private static final String ISSUER = "RewardHub";
    private static final String RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int RECOVERY_LENGTH = 10;

    private final JdbcTemplate jdbc;
    private final WalletService wallet;
    private final SecretBox box;
    private final Clock clock;
    private final PasswordEncoder passwords;
    private final SessionService sessions;
    private final NotificationService notifications;
    private final SecureRandom random = new SecureRandom();

    public MfaService(JdbcTemplate jdbc, WalletService wallet, SecretBox box, Clock clock, PasswordEncoder passwords,
                      SessionService sessions, NotificationService notifications) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.box = box;
        this.clock = clock;
        this.passwords = passwords;
        this.sessions = sessions;
        this.notifications = notifications;
    }

    // ------------------------------------------------------------------ operatii pentru contul curent

    @Transactional
    public Setup startSetup(String userId, String password) {
        return begin(lockWithPassword(userId, password));
    }

    /** Activeaza 2FA; sesiunea curenta devine confirmata, iar celelalte sesiuni ale contului se inchid. */
    @Transactional
    public List<String> enable(String userId, String sessionId, String code) {
        UserProfile locked = wallet.lock(userId);
        List<String> codes = confirm(locked, code);
        sessions.promoteToMfa(userId, sessionId);
        notifications.notify(userId, "SECURITY", "Autentificarea în doi pași este activă 🔐",
                "Contul cere acum și codul din aplicația de autentificare. Celelalte sesiuni au fost deconectate.", "🔐", "#/profil");
        return codes;
    }

    @Transactional
    public void turnOff(String userId, String sessionId, String password, String code) {
        UserProfile locked = lockWithPassword(userId, password);
        disable(locked, code);
        sessions.clearMfa(userId, sessionId);
        notifications.notify(userId, "SECURITY", "Autentificarea în doi pași a fost dezactivată",
                "Dacă nu ai făcut tu această schimbare, schimbă parola și activează din nou verificarea. Celelalte sesiuni au fost închise.", "⚠️", "#/profil");
    }

    @Transactional
    public List<String> newRecoveryCodes(String userId, String sessionId, String password, String code) {
        List<String> codes = regenerate(lockWithPassword(userId, password), code);
        if (sessionId != null) {
            sessions.revokeOthers(userId, sessionId);
        }
        return codes;
    }

    private UserProfile lockWithPassword(String userId, String password) {
        UserProfile locked = wallet.lock(userId);
        if (locked.getPassword() == null || !passwords.matches(password == null ? "" : password, locked.getPassword())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "WRONG_PASSWORD", "Parola curentă nu este corectă.");
        }
        return locked;
    }

    public record Status(boolean enabled, boolean pending, int recoveryCodesLeft, Instant enabledAt) {}

    public record Setup(String secret, String uri, String issuer, String account, int digits, long period) {}

    @Transactional(readOnly = true)
    public Status status(String userId) {
        var rows = jdbc.query("SELECT enabled_at FROM user_mfa WHERE user_id = ?",
                (rs, i) -> rs.getTimestamp("enabled_at"), userId);
        if (rows.isEmpty()) {
            return new Status(false, false, 0, null);
        }
        Timestamp enabledAt = rows.get(0);
        Integer left = jdbc.queryForObject(
                "SELECT count(*) FROM user_mfa_recovery_codes WHERE user_id = ? AND used_at IS NULL", Integer.class, userId);
        return new Status(enabledAt != null, enabledAt == null, left == null ? 0 : left,
                enabledAt == null ? null : enabledAt.toInstant());
    }

    @Transactional(readOnly = true)
    public boolean isEnabled(String userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM user_mfa WHERE user_id = ? AND enabled_at IS NOT NULL)", Boolean.class, userId));
    }

    /** Genereaza (sau inlocuieste) un secret neconfirmat. Contul trebuie sa fie blocat de apelant. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Setup begin(UserProfile locked) {
        if (isEnabled(locked.getId())) {
            throw ApiException.conflict("MFA_ALREADY_ENABLED", "Autentificarea în doi pași este deja activă.");
        }
        byte[] secret = Totp.newSecret();
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.update("""
                INSERT INTO user_mfa (user_id, secret_enc, enabled_at, last_used_step, created_at, updated_at)
                VALUES (?, ?, NULL, 0, ?, ?)
                ON CONFLICT (user_id) DO UPDATE SET secret_enc = EXCLUDED.secret_enc, enabled_at = NULL,
                    last_used_step = 0, updated_at = EXCLUDED.updated_at
                """, locked.getId(), box.seal(secret, context(locked.getId())), now, now);
        String encoded = Totp.base32(secret);
        String account = locked.getEmail();
        String label = enc(ISSUER) + ":" + enc(account);
        String uri = "otpauth://totp/" + label + "?secret=" + encoded + "&issuer=" + enc(ISSUER)
                + "&algorithm=SHA1&digits=" + Totp.DIGITS + "&period=" + Totp.STEP_SECONDS;
        return new Setup(encoded, uri, ISSUER, account, Totp.DIGITS, Totp.STEP_SECONDS);
    }

    /** Confirma secretul neconfirmat cu un cod din aplicatie si emite codurile de recuperare. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<String> confirm(UserProfile locked, String code) {
        var row = load(locked.getId());
        if (row == null || row.enabledAt() != null) {
            throw ApiException.badRequest("MFA_NOT_PENDING", "Pornește din nou configurarea autentificării în doi pași.");
        }
        long step = Totp.match(row.secret(), clean(code), clock.instant().getEpochSecond(), row.lastUsedStep());
        if (step < 0) {
            throw invalidCode();
        }
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.update("UPDATE user_mfa SET enabled_at = ?, last_used_step = ?, updated_at = ? WHERE user_id = ?",
                now, step, now, locked.getId());
        return replaceRecoveryCodes(locked.getId());
    }

    /**
     * Verifica un cod TOTP sau un cod de recuperare si il consuma. Contul trebuie sa fie blocat.
     * Returneaza "totp", "recovery" sau null.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String consume(UserProfile locked, String rawCode) {
        var row = load(locked.getId());
        if (row == null || row.enabledAt() == null) {
            return null;
        }
        String code = clean(rawCode);
        if (code.length() == Totp.DIGITS) {
            long step = Totp.match(row.secret(), code, clock.instant().getEpochSecond(), row.lastUsedStep());
            if (step < 0) {
                return null;
            }
            jdbc.update("UPDATE user_mfa SET last_used_step = ?, updated_at = ? WHERE user_id = ?",
                    step, Timestamp.from(clock.instant()), locked.getId());
            return "totp";
        }
        if (code.length() == RECOVERY_LENGTH) {
            int used = jdbc.update("""
                    UPDATE user_mfa_recovery_codes SET used_at = ?
                    WHERE user_id = ? AND code_hash = ? AND used_at IS NULL
                    """, Timestamp.from(clock.instant()), locked.getId(), hash(code));
            return used == 1 ? "recovery" : null;
        }
        return null;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<String> regenerate(UserProfile locked, String code) {
        requireValid(locked, code);
        return replaceRecoveryCodes(locked.getId());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void disable(UserProfile locked, String code) {
        requireValid(locked, code);
        jdbc.update("DELETE FROM user_mfa_recovery_codes WHERE user_id = ?", locked.getId());
        jdbc.update("DELETE FROM user_mfa WHERE user_id = ?", locked.getId());
    }

    private void requireValid(UserProfile locked, String code) {
        if (!isEnabled(locked.getId())) {
            throw ApiException.badRequest("MFA_NOT_ENABLED", "Autentificarea în doi pași nu este activă.");
        }
        if (consume(locked, code) == null) {
            throw invalidCode();
        }
    }

    private List<String> replaceRecoveryCodes(String userId) {
        jdbc.update("DELETE FROM user_mfa_recovery_codes WHERE user_id = ?", userId);
        List<String> codes = new ArrayList<>(RECOVERY_CODES);
        while (codes.size() < RECOVERY_CODES) {
            StringBuilder sb = new StringBuilder(RECOVERY_LENGTH);
            for (int i = 0; i < RECOVERY_LENGTH; i++) {
                sb.append(RECOVERY_ALPHABET.charAt(random.nextInt(RECOVERY_ALPHABET.length())));
            }
            String code = sb.toString();
            if (!codes.contains(code)) {
                codes.add(code);
            }
        }
        jdbc.batchUpdate("INSERT INTO user_mfa_recovery_codes (user_id, code_hash) VALUES (?, ?)",
                codes.stream().map(c -> new Object[] {userId, hash(c)}).toList());
        return codes.stream().map(c -> c.substring(0, 5) + "-" + c.substring(5)).toList();
    }

    private record Row(byte[] secret, Timestamp enabledAt, long lastUsedStep) {}

    private Row load(String userId) {
        var rows = jdbc.query("SELECT secret_enc, enabled_at, last_used_step FROM user_mfa WHERE user_id = ?",
                (rs, i) -> new Row(box.open(rs.getString("secret_enc"), context(userId)),
                        rs.getTimestamp("enabled_at"), rs.getLong("last_used_step")), userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    static String clean(String code) {
        if (code == null) {
            return "";
        }
        String c = code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        return c.length() > 32 ? "" : c;
    }

    private static String hash(String normalized) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(("rewardhub-recovery:" + normalized).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String context(String userId) {
        return "user_mfa:" + userId;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    public static ApiException invalidCode() {
        return new ApiException(HttpStatus.BAD_REQUEST, "MFA_INVALID_CODE", "Codul nu este valid sau a fost deja folosit.");
    }

    public static Map<String, Object> statusMap(Status s, boolean sessionVerified, boolean requiredForAdmin) {
        java.util.LinkedHashMap<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("enabled", s.enabled());
        m.put("pending", s.pending());
        m.put("recoveryCodesLeft", s.recoveryCodesLeft());
        m.put("enabledAt", s.enabledAt());
        m.put("sessionVerified", sessionVerified);
        m.put("requiredForAdmin", requiredForAdmin);
        return m;
    }
}
