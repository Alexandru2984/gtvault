package gtshop.security;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Pasul intermediar dintre parola corecta si codul 2FA. Provocarea este un identificator aleatoriu
 * de 256 de biti, valabil cateva minute si pentru un numar mic de incercari; nu este un token de acces.
 * Aplicatia ruleaza intr-o singura instanta; la repornire utilizatorul reia autentificarea.
 */
@Component
public class MfaChallenges {
    static final Duration TTL = Duration.ofMinutes(5);
    static final int MAX_ATTEMPTS = 5;
    private static final int MAX_PENDING = 10_000;

    public record Challenge(String userId, int tokenVersion, String email, Instant expiresAt, int attempts) {}

    private final ConcurrentHashMap<String, Challenge> pending = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;

    public MfaChallenges(Clock clock) {
        this.clock = clock;
    }

    /** Returneaza gol daca tabela este plina chiar si dupa eliminarea provocarilor expirate. */
    public Optional<String> create(String userId, int tokenVersion, String email) {
        if (pending.size() >= MAX_PENDING) {
            purge();
            if (pending.size() >= MAX_PENDING) {
                return Optional.empty();
            }
        }
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String id = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        pending.put(id, new Challenge(userId, tokenVersion, email, clock.instant().plus(TTL), 0));
        return Optional.of(id);
    }

    /** Provocarea activa, fara a consuma o incercare. */
    public Optional<Challenge> peek(String id) {
        if (id == null || id.length() != 43) {
            return Optional.empty();
        }
        Challenge c = pending.get(id);
        if (c == null) {
            return Optional.empty();
        }
        if (!clock.instant().isBefore(c.expiresAt())) {
            pending.remove(id, c);
            return Optional.empty();
        }
        return Optional.of(c);
    }

    /** Inregistreaza o incercare gresita; dupa ultima incercare provocarea dispare. */
    public void failed(String id) {
        pending.computeIfPresent(id, (k, c) -> c.attempts() + 1 >= MAX_ATTEMPTS ? null
                : new Challenge(c.userId(), c.tokenVersion(), c.email(), c.expiresAt(), c.attempts() + 1));
    }

    public void consume(String id) {
        pending.remove(id);
    }

    public void reset() {
        pending.clear();
    }

    @Scheduled(fixedDelay = 60_000)
    void purge() {
        Instant now = clock.instant();
        pending.values().removeIf(c -> !now.isBefore(c.expiresAt()));
    }
}
