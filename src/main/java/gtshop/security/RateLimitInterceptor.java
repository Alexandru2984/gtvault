package gtshop.security;

import gtshop.web.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class RateLimitInterceptor implements HandlerInterceptor {
    private final RateLimiter limiter;
    private final ClientIpResolver ipResolver;
    private final CurrentUser currentUser;

    public RateLimitInterceptor(RateLimiter limiter, ClientIpResolver ipResolver, CurrentUser currentUser) {
        this.limiter = limiter;
        this.ipResolver = ipResolver;
        this.currentUser = currentUser;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        String path = canonicalPath(request);
        boolean safe = java.util.Set.of("GET", "HEAD", "OPTIONS").contains(request.getMethod());
        boolean account = path.startsWith("/api/auth/")
                || java.util.Set.of("/api/user/me", "/api/user/profile", "/api/user/avatar", "/api/user/account/delete").contains(path)
                || path.equals("/api/notifications")
                || path.startsWith("/api/notifications/")
                || ("POST".equals(request.getMethod()) && path.matches("^/api/orders/[^/]+/cancel$"));
        if (!safe && !account && currentUser.optionalId().isPresent()
                && !Boolean.TRUE.equals(request.getAttribute("rewardhub.emailVerified"))) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "EMAIL_UNVERIFIED",
                    "Confirmă adresa de email pentru a primi sau folosi punctele AP.");
        }
        RateLimit[] limits = method.getMethod().getAnnotationsByType(RateLimit.class);
        if (limits.length == 0) {
            return true;
        }
        String ip = ClientIpResolver.bucket(ipResolver.resolve(request));
        for (RateLimit rl : limits) {
            String subject = rl.scope() == RateLimit.Scope.IP ? "ip:" + ip
                    : currentUser.optionalId().map(id -> "u:" + id).orElse("ip:" + ip);
            String key = rl.name() + "|" + subject;
            if (!limiter.tryAcquire(key, rl.limit(), rl.windowSeconds() * 1000L)) {
                throw ApiException.tooManyRequests("Prea multe cereri. Încearcă din nou puțin mai târziu.");
            }
        }
        return true;
    }

    public static String canonicalPath(HttpServletRequest request) {
        String raw = request.getRequestURI().substring(request.getContextPath().length());
        StringBuilder out = new StringBuilder(raw.length());
        for (String segment : raw.split("/")) {
            int semi = segment.indexOf(';');
            String clean = semi >= 0 ? segment.substring(0, semi) : segment;
            if (!clean.isEmpty()) {
                out.append('/').append(clean);
            }
        }
        return out.isEmpty() ? "/" : out.toString();
    }
}
