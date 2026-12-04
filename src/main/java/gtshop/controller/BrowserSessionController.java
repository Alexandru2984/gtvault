package gtshop.controller;

import gtshop.dto.UserSummary;
import gtshop.security.CurrentUser;
import gtshop.service.SessionService;
import gtshop.service.UserService;
import java.util.Map;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class BrowserSessionController {
    private final CurrentUser current;
    private final SessionService sessions;
    private final UserService users;

    public BrowserSessionController(CurrentUser current, SessionService sessions, UserService users) {
        this.current = current;
        this.sessions = sessions;
        this.users = users;
    }

    @GetMapping("/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }

    @GetMapping("/session")
    public Map<String, Object> session() {
        var principal = current.optional();
        if (principal.isEmpty()) return Map.of("authenticated", false);
        var user = principal.get();
        return sessions.list(user.id(), user.sessionId()).stream().filter(SessionService.SessionView::current).findFirst()
                .<Map<String, Object>>map(session -> Map.of("authenticated", true, "sessionId", session.id(),
                        "expiresAt", session.expiresAt(), "user", UserSummary.of(users.getCurrentUser())))
                .orElseGet(() -> Map.of("authenticated", false));
    }
}
