package gtshop.security;

import gtshop.config.AppProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.stereotype.Component;

/** Transportul browserului este separat de clienții Bearer; selectarea Bearer nu cade înapoi pe cookie. */
@Component
public class SessionCookies {
    public static final String TRANSPORT_HEADER = "X-Session-Transport";
    public static final String SESSION_HEADER = "X-Session-ID";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
    private final boolean secure;
    private final String name;
    private final CookieCsrfTokenRepository csrf = new CookieCsrfTokenRepository();

    public SessionCookies(AppProperties props) {
        secure = props.isSessionCookieSecure();
        name = secure ? "__Host-rh-session" : "rh-session";
        csrf.setCookieName(secure ? "__Host-rh-csrf" : "rh-csrf");
        csrf.setCookiePath("/");
        csrf.setCookieCustomizer(cookie -> cookie.secure(secure).httpOnly(true).sameSite("Strict"));
    }

    public String name() { return name; }
    public CookieCsrfTokenRepository csrfRepository() { return csrf; }

    public String token(HttpServletRequest request) {
        if (request.getCookies() == null) return null;
        String value = null;
        for (Cookie cookie : request.getCookies()) {
            if (name.equals(cookie.getName())) {
                if (value != null) return null; // Nu alegem arbitrar între cookie-uri duplicate.
                value = cookie.getValue();
            }
        }
        return value;
    }

    public boolean browser(HttpServletRequest request) {
        return request.getHeader(HttpHeaders.AUTHORIZATION) == null
                && !"bearer".equalsIgnoreCase(request.getHeader(TRANSPORT_HEADER))
                && ("cookie".equalsIgnoreCase(request.getHeader(TRANSPORT_HEADER)) || token(request) != null);
    }

    public boolean needsCsrf(HttpServletRequest request) {
        return !SAFE_METHODS.contains(request.getMethod()) && browser(request);
    }

    public void issue(HttpServletRequest request, HttpServletResponse response, String token, Instant expiresAt) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(token)
                .maxAge(Duration.between(Instant.now(), expiresAt).isNegative() ? Duration.ZERO : Duration.between(Instant.now(), expiresAt))
                .build().toString());
        csrf.saveToken(null, request, response);
    }

    public void clear(HttpServletRequest request, HttpServletResponse response) {
        if (!browser(request)) return;
        response.addHeader(HttpHeaders.SET_COOKIE, cookie("").maxAge(Duration.ZERO).build().toString());
        csrf.saveToken(null, request, response);
    }

    private ResponseCookie.ResponseCookieBuilder cookie(String value) {
        return ResponseCookie.from(name, value).path("/").httpOnly(true).secure(secure).sameSite("Strict");
    }
}
