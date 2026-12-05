package gtshop.web;

import gtshop.dto.AuthResponse;
import gtshop.security.JwtTokenProvider;
import gtshop.security.SessionCookies;
import gtshop.service.SessionService;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/** Browserul nu primește JWT-ul în corpul răspunsului, inclusiv la rotație sau verificarea MFA. */
@RestControllerAdvice
public class BrowserAuthResponse implements ResponseBodyAdvice<AuthResponse> {
    private final SessionCookies cookies;
    private final JwtTokenProvider tokens;
    private final SessionService sessions;

    public BrowserAuthResponse(SessionCookies cookies, JwtTokenProvider tokens, SessionService sessions) {
        this.cookies = cookies;
        this.tokens = tokens;
        this.sessions = sessions;
    }

    @Override
    public boolean supports(MethodParameter method, Class<? extends HttpMessageConverter<?>> converter) {
        return AuthResponse.class.isAssignableFrom(method.getParameterType());
    }

    @Override
    public AuthResponse beforeBodyWrite(AuthResponse body, MethodParameter method, MediaType type,
            Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request, ServerHttpResponse response) {
        if (body != null && body.token() != null && request instanceof ServletServerHttpRequest req
                && response instanceof ServletServerHttpResponse res && cookies.browser(req.getServletRequest())) {
            String id = tokens.parse(body.token()).orElseThrow().sessionId();
            var deadline = sessions.list(body.user().id(), id).stream().filter(SessionService.SessionView::current)
                    .findFirst().orElseThrow().expiresAt();
            cookies.issue(req.getServletRequest(), res.getServletResponse(), body.token(), body.expiresAt());
            response.getHeaders().set(SessionService.EXPIRY_HEADER, deadline.toString());
            return body.browser(id, deadline);
        }
        return body;
    }
}
