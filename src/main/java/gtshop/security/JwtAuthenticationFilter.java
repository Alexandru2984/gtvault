package gtshop.security;

import gtshop.config.AppProperties;
import gtshop.model.UserProfile;
import gtshop.repository.UserRepository;
import gtshop.service.SessionService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import gtshop.web.GlobalExceptionHandler;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Autentifica cererea pe baza header-ului {@code Authorization: Bearer <jwt>}.
 * Token-ul este acceptat doar daca utilizatorul exista, nu este suspendat si versiunea token-ului
 * corespunde (schimbarea parolei / "deconectare peste tot" invalideaza token-urile vechi).
 * Un token invalid NU blocheaza cererea - aceasta continua ca anonima, iar regulile din
 * {@link SecurityConfig} decid accesul.
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private final JwtTokenProvider tokenProvider;
    private final UserRepository userRepository;
    private final SessionService sessions;
    private final boolean adminMfaRequired;
    private final SessionCookies cookies;
    private final tools.jackson.databind.ObjectMapper json;
    private final GlobalExceptionHandler errors;

    public JwtAuthenticationFilter(JwtTokenProvider tokenProvider, UserRepository userRepository, SessionService sessions,
                                   AppProperties props, SessionCookies cookies, tools.jackson.databind.ObjectMapper json,
                                   GlobalExceptionHandler errors) {
        this.tokenProvider = tokenProvider;
        this.userRepository = userRepository;
        this.sessions = sessions;
        this.adminMfaRequired = props.isAdminMfaRequired();
        this.cookies = cookies;
        this.json = json;
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Taburile cu module vechi trebuie reîncărcate înainte să poată crea alte credențiale JS.
        String fetchMode = request.getHeader("Sec-Fetch-Mode");
        String transport = request.getHeader(SessionCookies.TRANSPORT_HEADER);
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.startsWith("/api/") && ("cors".equals(fetchMode) || "same-origin".equals(fetchMode))
                && !"OPTIONS".equals(request.getMethod())
                && !"cookie".equalsIgnoreCase(transport) && !"bearer".equalsIgnoreCase(transport)) {
            response.setStatus(426);
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            json.writeValue(response.getOutputStream(), gtshop.web.GlobalExceptionHandler.body("CLIENT_UPDATE_REQUIRED",
                    "Aplicația a fost actualizată. Reîncarcă pagina înainte de a continua."));
            return;
        }
        String header = request.getHeader("Authorization");
        boolean browser = cookies.browser(request);
        String token = browser ? cookies.token(request) : header != null && header.startsWith("Bearer ") ? header.substring(7).trim() : null;
        try {
            if (token != null) {
                tokenProvider.parse(token).ifPresent(claims -> {
                    UserProfile user = userRepository.findById(claims.userId()).orElse(null);
                    if (user == null || user.isBanned() || user.getTokenVersion() != claims.tokenVersion()) {
                        return;
                    }
                    boolean background = path.equals("/api/auth/session") || path.equals("/api/auth/csrf")
                            || path.equals("/api/notifications/unread-count");
                    boolean expected = !browser || claims.sessionId().equals(request.getHeader(SessionCookies.SESSION_HEADER));
                    sessions.accepts(claims, user.isAdmin(), !background && expected).ifPresent(session -> {
                        request.setAttribute("rewardhub.emailVerified", user.isEmailVerified());
                        request.setAttribute(SessionService.EXPIRY_HEADER, session.expiresAt());
                        AuthUser principal = new AuthUser(user.getId(), user.getRole(), claims.sessionId(), session.mfaVerified());
                        // Rolul ADMIN se acorda numai sesiunilor confirmate cu al doilea factor.
                        String granted = user.isAdmin() && adminMfaRequired && !session.mfaVerified()
                                ? UserProfile.ROLE_USER : user.getRole();
                        var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + granted));
                        var auth = new UsernamePasswordAuthenticationToken(principal, null, authorities);
                        SecurityContextHolder.getContext().setAuthentication(auth);
                    });
                });
            }
        } catch (DataAccessException | TransactionException ex) {
            // Fara autentificare partiala si fara mesajele/cauzele SQL in raspuns ori log.
            SecurityContextHolder.clearContext();
            var failure = errors.handleDatabaseUnavailable(ex);
            response.setStatus(failure.getStatusCode().value());
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            response.setHeader("Retry-After", failure.getHeaders().getFirst("Retry-After"));
            json.writeValue(response.getOutputStream(), failure.getBody());
            return;
        }
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (browser && auth != null && auth.getPrincipal() instanceof AuthUser user
                && !path.equals("/api/auth/session") && !path.equals("/api/auth/csrf")
                && !user.sessionId().equals(request.getHeader(SessionCookies.SESSION_HEADER))) {
            response.setStatus(409);
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            json.writeValue(response.getOutputStream(), gtshop.web.GlobalExceptionHandler.body("SESSION_CHANGED",
                    "Sesiunea s-a schimbat. Verifică noul cont înainte de a repeta acțiunea."));
            return;
        }
        Object expiry = request.getAttribute(SessionService.EXPIRY_HEADER);
        if (expiry != null) response.setHeader(SessionService.EXPIRY_HEADER, expiry.toString());
        chain.doFilter(request, response);
    }
}
