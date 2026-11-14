package gtshop.security;

import java.security.Principal;

/**
 * Principalul autentificat (extras din JWT si verificat in baza de date la fiecare cerere).
 * {@code mfa} indica o sesiune confirmata cu al doilea factor.
 */
public record AuthUser(String id, String role, String sessionId, boolean mfa) implements Principal {
    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }

    @Override
    public String getName() {
        return id;
    }
}
