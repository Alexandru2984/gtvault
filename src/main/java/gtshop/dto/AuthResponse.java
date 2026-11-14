package gtshop.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

/**
 * Raspunsul autentificarii. Cand contul are 2FA, parola corecta produce doar o provocare
 * ({@code mfaRequired}, {@code challenge}), fara token si fara datele contului.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AuthResponse(boolean success, String message, String token, Instant expiresAt, UserSummary user,
                           Boolean mfaRequired, String challenge) {
    public static AuthResponse ok(String message, String token, Instant expiresAt, UserSummary user) {
        return new AuthResponse(true, message, token, expiresAt, user, null, null);
    }

    public static AuthResponse mfa(String challenge) {
        return new AuthResponse(true, "Introdu codul din aplicația de autentificare.", null, null, null, true, challenge);
    }
}
