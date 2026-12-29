package gtshop.service;

import gtshop.model.UserProfile;
import gtshop.security.JwtTokenProvider;
import gtshop.web.ApiException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;

/** Sesiuni revocabile. Ceasul real este același folosit de JWT, independent de calendarul jocurilor. */
@Service
public class SessionService {
    public static final int MAX_SESSIONS = 10;
    public static final Duration ADMIN_ABSOLUTE = Duration.ofHours(8);
    public static final Duration ADMIN_IDLE = Duration.ofMinutes(15);
    public static final String EXPIRY_HEADER = "X-Session-Expires-At";
    private final JdbcTemplate jdbc;
    private final JwtTokenProvider tokens;
    private final WalletService wallet;

    public SessionService(JdbcTemplate jdbc, JwtTokenProvider tokens, WalletService wallet) {
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.wallet = wallet;
    }

    public record SessionView(String id, String device, Instant createdAt, Instant lastSeenAt,
                              Instant expiresAt, boolean current, boolean mfa) {}

    /** Starea unei sesiuni valide: daca a fost confirmata cu al doilea factor. */
    public record SessionState(boolean mfaVerified, Instant expiresAt) {}

    private record Stored(Instant createdAt, Instant lastSeenAt, Instant expiresAt, boolean mfa) {}

    /** Apelantul deține blocarea utilizatorului, inclusiv la autentificări simultane. */
    @Transactional(propagation = Propagation.MANDATORY)
    public JwtTokenProvider.IssuedToken issue(UserProfile user, String userAgent) {
        return issue(user, userAgent, false);
    }

    /** {@code mfa} marcheaza sesiunea ca fiind confirmata cu al doilea factor (sau mostenita dintr-una confirmata). */
    @Transactional(propagation = Propagation.MANDATORY)
    public JwtTokenProvider.IssuedToken issue(UserProfile user, String userAgent, boolean mfa) {
        return issue(user, userAgent, mfa, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public JwtTokenProvider.IssuedToken issue(UserProfile user, String userAgent, boolean mfa, Instant expiryCeiling) {
        Instant now = Instant.now();
        jdbc.update("DELETE FROM user_sessions WHERE user_id = ? AND (expires_at <= ? OR token_version <> ?)",
                user.getId(), Timestamp.from(now), user.getTokenVersion());
        if (user.isAdmin()) {
            jdbc.update("DELETE FROM user_sessions WHERE user_id = ? AND (created_at <= ? OR last_seen_at <= ?)",
                    user.getId(), Timestamp.from(now.minus(ADMIN_ABSOLUTE)), Timestamp.from(now.minus(ADMIN_IDLE)));
            expiryCeiling = earlier(expiryCeiling, now.plus(ADMIN_ABSOLUTE));
        }
        // Păstrăm cele mai noi nouă sesiuni înainte de a crea sesiunea nouă.
        jdbc.update("""
                DELETE FROM user_sessions WHERE user_id = ? AND id IN
                (SELECT id FROM user_sessions WHERE user_id = ? ORDER BY created_at DESC, id DESC OFFSET ?)
                """, user.getId(), user.getId(), MAX_SESSIONS - 1);
        var issued = tokens.generateToken(user.getId(), user.getTokenVersion(), expiryCeiling);
        jdbc.update("""
                INSERT INTO user_sessions (id, user_id, token_version, device, created_at, last_seen_at, expires_at, mfa_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, issued.id(), user.getId(), user.getTokenVersion(), device(userAgent),
                Timestamp.from(issued.issuedAt()), Timestamp.from(issued.issuedAt()), Timestamp.from(issued.expiresAt()),
                mfa ? Timestamp.from(issued.issuedAt()) : null);
        return issued;
    }

    @Transactional
    public java.util.Optional<SessionState> accepts(JwtTokenProvider.TokenClaims claims, boolean admin, boolean activity) {
        var row = stored(claims.userId(), claims.sessionId(), claims.tokenVersion());
        if (row.isEmpty()) return java.util.Optional.empty();
        Instant now = Instant.now();
        Stored session = row.get();
        if (!deadline(session, admin).isAfter(now)) {
            jdbc.update("DELETE FROM user_sessions WHERE id = ?", claims.sessionId());
            return java.util.Optional.empty();
        }
        // Pollingul și bootstrapul nu sunt activitate. Blocarea rândului împiedică reînvierea la limită.
        Duration interval = admin ? Duration.ofMinutes(1) : Duration.ofMinutes(5);
        if (activity && session.lastSeenAt().isBefore(now.minus(interval))) {
            jdbc.update("UPDATE user_sessions SET last_seen_at = ? WHERE id = ? AND last_seen_at < ?",
                    Timestamp.from(now), claims.sessionId(), Timestamp.from(now.minus(interval)));
            session = new Stored(session.createdAt(), now, session.expiresAt(), session.mfa());
        }
        return java.util.Optional.of(new SessionState(session.mfa(), deadline(session, admin)));
    }

    /** Rotația nu poate transforma o autentificare veche într-una cu alte opt ore. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Instant rotationDeadline(UserProfile user, String sessionId) {
        Stored row = stored(user.getId(), sessionId, user.getTokenVersion()).orElseThrow(SessionService::expired);
        if (!deadline(row, user.isAdmin()).isAfter(Instant.now())) throw expired();
        return user.isAdmin() ? earlier(row.expiresAt(), row.createdAt().plus(ADMIN_ABSOLUTE)) : null;
    }

    private java.util.Optional<Stored> stored(String userId, String id, int version) {
        return jdbc.query("""
                SELECT created_at, last_seen_at, expires_at, mfa_at IS NOT NULL AS mfa
                FROM user_sessions WHERE id = ? AND user_id = ? AND token_version = ? FOR UPDATE
                """, (rs, row) -> new Stored(rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("last_seen_at").toInstant(), rs.getTimestamp("expires_at").toInstant(), rs.getBoolean("mfa")),
                id, userId, version).stream().findFirst();
    }

    private static Instant deadline(Stored row, boolean admin) {
        return admin ? earlier(row.expiresAt(), earlier(row.createdAt().plus(ADMIN_ABSOLUTE), row.lastSeenAt().plus(ADMIN_IDLE)))
                : row.expiresAt();
    }

    private static Instant earlier(Instant first, Instant second) {
        return first == null || second.isBefore(first) ? second : first;
    }

    private static ApiException expired() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "SESSION_EXPIRED", "Sesiunea a expirat. Autentifică-te din nou.");
    }

    /** Sesiunea curenta a dovedit al doilea factor; celelalte sesiuni ale contului sunt inchise. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void promoteToMfa(String userId, String sessionId) {
        jdbc.update("UPDATE user_sessions SET mfa_at = ? WHERE id = ? AND user_id = ?",
                Timestamp.from(Instant.now()), sessionId, userId);
        jdbc.update("DELETE FROM user_sessions WHERE user_id = ? AND id <> ?", userId, sessionId);
    }

    /** Dupa dezactivarea 2FA nicio sesiune nu mai este considerata confirmata cu al doilea factor. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void clearMfa(String userId) {
        clearMfa(userId, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void clearMfa(String userId, String keepSessionId) {
        jdbc.update("UPDATE user_sessions SET mfa_at = NULL WHERE user_id = ?", userId);
        if (keepSessionId != null) {
            revokeOthers(userId, keepSessionId);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeOthers(String userId, String keepSessionId) {
        jdbc.update("DELETE FROM user_sessions WHERE user_id = ? AND id <> ?", userId, keepSessionId);
    }

    @Transactional(readOnly = true)
    public List<SessionView> list(String userId, String currentId) {
        Instant now = Instant.now();
        return jdbc.query("""
                SELECT s.*, u.role FROM user_sessions s JOIN users u ON u.id = s.user_id
                WHERE s.user_id = ? AND s.token_version = u.token_version AND s.expires_at > ?
                ORDER BY s.created_at DESC, s.id DESC
                """, (rs, row) -> new SessionView(rs.getString("id"), rs.getString("device"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("last_seen_at").toInstant(),
                deadline(new Stored(rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("last_seen_at").toInstant(),
                        rs.getTimestamp("expires_at").toInstant(), rs.getTimestamp("mfa_at") != null), "ADMIN".equals(rs.getString("role"))),
                rs.getString("id").equals(currentId),
                rs.getTimestamp("mfa_at") != null),
                userId, Timestamp.from(now)).stream().filter(view -> view.expiresAt().isAfter(now)).toList();
    }

    @Transactional
    public void revoke(String userId, String sessionId) {
        wallet.lock(userId);
        if (jdbc.update("DELETE FROM user_sessions WHERE id = ? AND user_id = ?", sessionId, userId) == 0) {
            throw ApiException.notFound("Sesiunea nu a fost găsită sau a fost deja închisă.");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeAll(String userId) {
        jdbc.update("DELETE FROM user_sessions WHERE user_id = ?", userId);
    }

    @Scheduled(cron = "0 45 3 * * *")
    @Transactional
    public void purgeExpired() {
        Instant now = Instant.now();
        jdbc.update("""
                DELETE FROM user_sessions s USING users u WHERE s.user_id = u.id AND
                (s.expires_at <= ? OR (u.role = 'ADMIN' AND (s.created_at <= ? OR s.last_seen_at <= ?)))
                """, Timestamp.from(now), Timestamp.from(now.minus(ADMIN_ABSOLUTE)), Timestamp.from(now.minus(ADMIN_IDLE)));
    }

    private static String device(String raw) {
        if (raw == null || raw.isBlank()) return "Dispozitiv necunoscut";
        String ua = raw.substring(0, Math.min(raw.length(), 512));
        String browser = ua.contains("Edg/") ? "Edge" : ua.contains("OPR/") ? "Opera"
                : ua.contains("Firefox/") || ua.contains("FxiOS/") ? "Firefox"
                : ua.contains("Chrome/") || ua.contains("CriOS/") ? "Chrome"
                : ua.contains("Safari/") ? "Safari" : "Browser necunoscut";
        String os = ua.contains("Android") ? "Android" : ua.contains("iPhone") || ua.contains("iPad") ? "iOS"
                : ua.contains("Windows") ? "Windows" : ua.contains("Macintosh") ? "macOS"
                : ua.contains("Linux") ? "Linux" : "sistem necunoscut";
        return browser + " · " + os;
    }
}
