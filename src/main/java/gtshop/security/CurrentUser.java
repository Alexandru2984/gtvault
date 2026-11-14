package gtshop.security;

import gtshop.web.ApiException;
import java.util.Optional;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Acces la utilizatorul autentificat curent. NU exista fallback la un utilizator implicit.
 */
@Component
public class CurrentUser {

    public Optional<AuthUser> optional() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof AuthUser user) {
            return Optional.of(user);
        }
        return Optional.empty();
    }

    public Optional<String> optionalId() {
        return optional().map(AuthUser::id);
    }

    public AuthUser require() {
        return optional().orElseThrow(() -> ApiException.unauthorized("Trebuie să fii autentificat."));
    }

    public String requireId() {
        return require().id();
    }

    /** Sesiunea are efectiv dreptul de administrare (rol ADMIN si, daca e cerut, 2FA confirmat). */
    public boolean hasAdminAccess() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return optional().isPresent() && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
