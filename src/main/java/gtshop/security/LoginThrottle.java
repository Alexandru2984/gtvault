package gtshop.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Limiteaza incercarile esuate de autentificare pentru un cont, pe langa limita per IP.
 *
 * <p>Doua praguri: unul per (cont, sursa), care opreste rapid ghicirea dintr-o singura retea,
 * si unul global per cont, care opreste credential stuffing-ul distribuit pe multe adrese.
 * Pragul global este mai mare, astfel incat blocarea intentionata a unui cont strain cere
 * multe surse distincte. Se aplica identic adreselor fara cont, deci nu dezvaluie existenta lor.
 * Adresa de email apare in memorie doar ca hash.</p>
 *
 * <p>Foloseste o tabela proprie: chiar daca un atacator o umple cu adrese inventate, limitele
 * celorlalte endpoint-uri raman neafectate.</p>
 */
@Component
public class LoginThrottle {
    static final int PER_SOURCE_FAILURES = 5;
    static final long PER_SOURCE_WINDOW_MS = 15 * 60_000L;
    static final int PER_ACCOUNT_FAILURES = 30;
    static final long PER_ACCOUNT_WINDOW_MS = 60 * 60_000L;

    private final RateLimiter limiter = new RateLimiter();

    public boolean blocked(String email, String ip) {
        String account = accountKey(email);
        return limiter.isExhausted(account, PER_ACCOUNT_FAILURES, PER_ACCOUNT_WINDOW_MS)
                || limiter.isExhausted(sourceKey(account, ip), PER_SOURCE_FAILURES, PER_SOURCE_WINDOW_MS);
    }

    public void failure(String email, String ip) {
        String account = accountKey(email);
        limiter.tryAcquire(account, Integer.MAX_VALUE, PER_ACCOUNT_WINDOW_MS);
        limiter.tryAcquire(sourceKey(account, ip), Integer.MAX_VALUE, PER_SOURCE_WINDOW_MS);
    }

    /** O autentificare reusita sterge numai istoricul sursei curente; pragul global ramane. */
    public void success(String email, String ip) {
        limiter.forget(sourceKey(accountKey(email), ip));
    }

    public void reset() {
        limiter.reset();
    }

    @Scheduled(fixedDelay = 60_000)
    void cleanup() {
        limiter.cleanup();
    }

    private static String sourceKey(String accountKey, String ip) {
        return accountKey + "|" + ClientIpResolver.bucket(ip == null ? "-" : ip);
    }

    static String accountKey(String email) {
        String normalized = gtshop.util.InputSanitizer.trimEmail(email).toLowerCase(Locale.ROOT);
        if (normalized.length() > 320) {
            normalized = normalized.substring(0, 320);
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8));
            return "login-fail|" + HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
