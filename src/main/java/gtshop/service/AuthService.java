package gtshop.service;

import gtshop.game.Badge;
import gtshop.dto.AuthResponse;
import gtshop.dto.UserSummary;
import gtshop.model.TxType;
import gtshop.model.UserProfile;
import gtshop.repository.UserRepository;
import gtshop.util.AvatarCatalog;
import gtshop.util.Ids;
import gtshop.util.InputSanitizer;
import gtshop.util.PasswordPolicy;
import gtshop.security.LoginThrottle;
import gtshop.security.MfaChallenges;
import gtshop.web.ApiException;
import java.util.Locale;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    public static final int WELCOME_BONUS = 1000;
    public static final int REFERRAL_NEW_USER_BONUS = 200;
    public static final int REFERRAL_REFERRER_BONUS = 300;
    /** Peste aceasta limita, recomandarile nu mai aduc puncte celui care invita (anti-sybil). */
    public static final int MAX_REWARDED_REFERRALS = 20;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final SessionService sessions;
    private final WalletService wallet;
    private final NotificationService notifications;
    private final BadgeService badges;
    private final LoginThrottle throttle;
    private final MfaService mfa;
    private final MfaChallenges challenges;
    /** Hash folosit cand email-ul nu exista, ca timpul de raspuns sa nu dezvaluie conturile. */
    private final String dummyHash;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, SessionService sessions,
                       WalletService wallet, NotificationService notifications,
                       BadgeService badges, LoginThrottle throttle, MfaService mfa, MfaChallenges challenges) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.sessions = sessions;
        this.wallet = wallet;
        this.notifications = notifications;
        this.badges = badges;
        this.throttle = throttle;
        this.mfa = mfa;
        this.challenges = challenges;
        this.dummyHash = passwordEncoder.encode("dummy-password-for-timing-" + Ids.code(8));
    }

    public static void validateNewPassword(String password, String email, String name) {
        PasswordPolicy.validate(password, email, name);
    }

    @Transactional
    public AuthResponse register(String rawEmail, String password, String rawName, String rawReferral, String userAgent) {
        String email = InputSanitizer.normalizeEmail(rawEmail);
        String name = InputSanitizer.cleanName(rawName);
        validateNewPassword(password, email, name);

        if (userRepository.existsByEmail(email)) {
            throw ApiException.conflict("EMAIL_TAKEN", "Există deja un cont cu acest email. Încearcă să te autentifici.");
        }

        UserProfile referrer = null;
        if (rawReferral != null && !rawReferral.isBlank()) {
            String code = rawReferral.trim().toUpperCase(Locale.ROOT);
            referrer = userRepository.findByReferralCode(code).orElse(null);
            if (referrer == null) {
                throw ApiException.badRequest("INVALID_REFERRAL", "Codul de recomandare nu există. Verifică-l sau lasă câmpul gol.");
            }
        }

        UserProfile user = new UserProfile();
        user.setId(Ids.prefixed("user-"));
        user.setEmail(email);
        user.setPassword(passwordEncoder.encode(password));
        user.setName(name);
        user.setAvatar(AvatarCatalog.DEFAULT);
        user.setReferralCode(uniqueReferralCode());
        user.setRole(UserProfile.ROLE_USER);
        user.setActivityPoints(0);
        if (referrer != null) {
            user.setReferredBy(referrer.getReferralCode());
        }
        try {
            userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("EMAIL_TAKEN", "Există deja un cont cu acest email.");
        }

        UserProfile locked = wallet.lock(user.getId());
        wallet.credit(locked, WELCOME_BONUS, TxType.WELCOME_BONUS, "Bonus de bun venit RewardHub");
        if (referrer != null) {
            wallet.credit(locked, REFERRAL_NEW_USER_BONUS, TxType.REFERRAL_BONUS,
                    "Bonus recomandare (cod " + referrer.getReferralCode() + ")");
            rewardReferrer(referrer.getId(), name);
        }

        var issued = sessions.issue(locked, userAgent);
        return AuthResponse.ok("Cont creat cu succes!", issued.token(), issued.expiresAt(), UserSummary.of(locked));
    }

    private void rewardReferrer(String referrerId, String newUserName) {
        UserProfile referrer = wallet.lock(referrerId);
        int alreadyInvited = userRepository.countByReferredBy(referrer.getReferralCode());
        // countByReferredBy include deja noul cont (salvat cu flush)
        if (alreadyInvited <= MAX_REWARDED_REFERRALS) {
            wallet.credit(referrer, REFERRAL_REFERRER_BONUS, TxType.REFERRAL_BONUS,
                    "Bonus recomandare prieten: " + newUserName);
            notifications.notify(referrer.getId(), "REFERRAL", "Prietenul tău s-a alăturat! 🤝",
                    newUserName + " s-a înscris cu codul tău. Ai primit +" + REFERRAL_REFERRER_BONUS + " AP.", "🤝", "#/profil");
            badges.evaluate(referrer, Badge.RECRUITER, Badge.INFLUENCER);
        } else {
            notifications.notify(referrer.getId(), "REFERRAL", "Un nou membru prin codul tău",
                    newUserName + " s-a înscris cu codul tău (limita de recompense pentru recomandări a fost atinsă).", "🤝", "#/profil");
        }
    }

    private String uniqueReferralCode() {
        for (int i = 0; i < 10; i++) {
            String code = "GT-" + Ids.code(6);
            if (!userRepository.existsByReferralCode(code)) {
                return code;
            }
        }
        throw new IllegalStateException("Nu s-a putut genera un cod de recomandare unic");
    }

    @Transactional
    public AuthResponse login(String rawEmail, String password, String userAgent, String clientIp) {
        requireLoginCapacity(rawEmail, clientIp);
        String email;
        try {
            email = InputSanitizer.normalizeEmail(rawEmail);
        } catch (ApiException e) {
            passwordEncoder.matches(password == null ? "" : password, dummyHash);
            throw failed(rawEmail, clientIp);
        }
        UserProfile user = userRepository.findByEmail(email).orElse(null);
        if (user == null || user.getPassword() == null || user.getPassword().isBlank()) {
            passwordEncoder.matches(password == null ? "" : password, dummyHash);
            throw failed(rawEmail, clientIp);
        }
        // Reîncărcăm sub blocare înainte de verificare, inclusiv pentru conturile suspendate.
        // Astfel o schimbare concurentă de parolă nu permite emiterea unei sesiuni cu parola veche.
        user = wallet.lockForAdmin(user.getId());
        // Încercările care au așteptat blocarea trebuie să respecte și eșecurile apărute între timp.
        requireLoginCapacity(rawEmail, clientIp);
        if (!passwordEncoder.matches(password == null ? "" : password, user.getPassword())) {
            throw failed(rawEmail, clientIp);
        }
        if (user.isBanned()) {
            throw ApiException.forbidden("Contul este suspendat. Contactează echipa Generația Tech.");
        }
        if (mfa.isEnabled(user.getId())) {
            // Parola este corecta, dar sesiunea se emite numai dupa al doilea factor.
            String challenge = challenges.create(user.getId(), user.getTokenVersion(), rawEmail)
                    .orElseThrow(() -> ApiException.tooManyRequests("Prea multe autentificări în curs. Încearcă din nou."));
            return AuthResponse.mfa(challenge);
        }
        throttle.success(rawEmail, clientIp);
        var issued = sessions.issue(user, userAgent);
        return AuthResponse.ok("Autentificare reușită!", issued.token(), issued.expiresAt(), UserSummary.of(user));
    }

    /** Al doilea pas al autentificarii: codul TOTP sau un cod de recuperare pentru provocarea primita. */
    @Transactional
    public AuthResponse verifyMfa(String challengeId, String code, String userAgent, String clientIp) {
        var initial = challenges.peek(challengeId).orElseThrow(AuthService::expiredChallenge);
        if (throttle.blocked(initial.email(), clientIp)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_THROTTLED",
                    "Prea multe încercări nereușite pentru acest cont. Încearcă din nou mai târziu.");
        }
        UserProfile user = wallet.lockForAdmin(initial.userId());
        // Recitim provocarea dupa blocare: incercarile simultane sunt numarate strict.
        var challenge = challenges.peek(challengeId).orElseThrow(AuthService::expiredChallenge);
        requireLoginCapacity(challenge.email(), clientIp);
        if (user.isBanned() || user.getTokenVersion() != challenge.tokenVersion()) {
            challenges.consume(challengeId);
            throw expiredChallenge();
        }
        String kind = mfa.consume(user, code);
        if (kind == null) {
            challenges.failed(challengeId);
            throttle.failure(challenge.email(), clientIp);
            throw MfaService.invalidCode();
        }
        challenges.consume(challengeId);
        throttle.success(challenge.email(), clientIp);
        var issued = sessions.issue(user, userAgent, true);
        String message = "recovery".equals(kind)
                ? "Autentificare reușită cu un cod de recuperare. Generează coduri noi dacă rămâi fără."
                : "Autentificare reușită!";
        return AuthResponse.ok(message, issued.token(), issued.expiresAt(), UserSummary.of(user));
    }

    private static ApiException expiredChallenge() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "MFA_CHALLENGE_EXPIRED",
                "Pasul de verificare a expirat. Autentifică-te din nou cu email și parolă.");
    }

    private void requireLoginCapacity(String email, String clientIp) {
        if (throttle.blocked(email, clientIp)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_THROTTLED",
                    "Prea multe încercări nereușite pentru acest cont. Încearcă din nou mai târziu.");
        }
    }

    /** Invalideaza toate token-urile emise anterior pentru acest cont. */
    @Transactional
    public AuthResponse logoutEverywhere(String userId, String sessionId, String userAgent, boolean mfaVerified) {
        UserProfile user = wallet.lock(userId);
        var ceiling = sessions.rotationDeadline(user, sessionId);
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.save(user);
        sessions.revokeAll(userId);
        var issued = sessions.issue(user, userAgent, mfaVerified && mfa.isEnabled(userId), ceiling);
        return AuthResponse.ok("Toate celelalte sesiuni au fost deconectate.", issued.token(), issued.expiresAt(), UserSummary.of(user));
    }

    @Transactional
    public AuthResponse changePassword(String userId, String sessionId, String currentPassword, String newPassword, String userAgent,
                                       boolean mfaVerified) {
        UserProfile user = wallet.lock(userId);
        if (user.getPassword() == null || !passwordEncoder.matches(currentPassword == null ? "" : currentPassword, user.getPassword())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "WRONG_PASSWORD", "Parola curentă nu este corectă.");
        }
        validateNewPassword(newPassword, user.getEmail(), user.getName());
        if (passwordEncoder.matches(newPassword, user.getPassword())) {
            throw ApiException.badRequest("Parola nouă trebuie să fie diferită de cea veche.");
        }
        var ceiling = sessions.rotationDeadline(user, sessionId);
        user.setPassword(passwordEncoder.encode(newPassword));
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.save(user);
        sessions.revokeAll(userId);
        var issued = sessions.issue(user, userAgent, mfaVerified && mfa.isEnabled(userId), ceiling);
        return AuthResponse.ok("Parola a fost schimbată. Celelalte sesiuni au fost deconectate.",
                issued.token(), issued.expiresAt(), UserSummary.of(user));
    }

    public boolean passwordMatches(UserProfile user, String password) {
        return user.getPassword() != null && passwordEncoder.matches(password == null ? "" : password, user.getPassword());
    }

    private ApiException failed(String rawEmail, String clientIp) {
        throttle.failure(rawEmail, clientIp);
        return invalidCredentials();
    }

    private static ApiException invalidCredentials() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Email sau parolă incorectă.");
    }
}
