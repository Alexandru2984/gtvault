package gtshop.controller;

import gtshop.security.RateLimit;
import gtshop.service.EmailIdentityService;
import gtshop.service.IdentityMailStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class EmailIdentityController {
    private final EmailIdentityService identity;
    private final IdentityMailStore mail;
    private final gtshop.security.CurrentUser current;
    private final gtshop.security.SessionCookies cookies;
    public EmailIdentityController(EmailIdentityService identity,IdentityMailStore mail,
                                   gtshop.security.CurrentUser current,gtshop.security.SessionCookies cookies) {
        this.identity=identity;this.mail=mail;this.current=current;this.cookies=cookies;
    }
    public record EmailRequest(@NotBlank @Email @Size(max=254) String email) {}
    public record VerifyRequest(@NotBlank @Size(max=128) String token,@NotBlank @Size(max=128) String password) {}
    public record ResetRequest(@NotBlank @Size(max=128) String token,@NotBlank @Size(max=128) String password) {}
    private Map<String,Object> accepted() { return Map.of("success",true,"message",
            "Dacă adresa poate fi folosită pentru această cerere, vei primi un email cu pașii următori."); }

    @PostMapping("/email/request")
    @RateLimit(name="identity-mail-request",limit=5,windowSeconds=600,scope=RateLimit.Scope.IP)
    @RateLimit(name="identity-mail-daily",limit=20,windowSeconds=86400,scope=RateLimit.Scope.IP)
    public Map<String,Object> request(@Valid @RequestBody EmailRequest request) { mail.request(request.email(),"VERIFY");return accepted(); }
    @PostMapping("/password/forgot")
    @RateLimit(name="identity-mail-request",limit=5,windowSeconds=600,scope=RateLimit.Scope.IP)
    @RateLimit(name="identity-mail-daily",limit=20,windowSeconds=86400,scope=RateLimit.Scope.IP)
    public Map<String,Object> forgot(@Valid @RequestBody EmailRequest request) { mail.request(request.email(),"RESET");return accepted(); }
    @PostMapping("/email/verify")
    @RateLimit(name="identity-link",limit=20,windowSeconds=600,scope=RateLimit.Scope.IP)
    public Map<String,Object> verify(@Valid @RequestBody VerifyRequest request,jakarta.servlet.http.HttpServletRequest http,
                                    jakarta.servlet.http.HttpServletResponse response) {
        String owner=identity.verify(request.token(),request.password());
        boolean closed=current.optionalId().filter(owner::equals).isPresent();
        if(closed) cookies.clear(http,response);
        return Map.of("success",true,"sessionClosed",closed,"message","Email confirmat. Intră din nou în cont pentru a continua.");
    }
    @PostMapping("/password/reset")
    @RateLimit(name="identity-reset",limit=10,windowSeconds=600,scope=RateLimit.Scope.IP)
    public Map<String,Object> reset(@Valid @RequestBody ResetRequest request,jakarta.servlet.http.HttpServletRequest http,
                                   jakarta.servlet.http.HttpServletResponse response) {
        String owner=identity.resetPassword(request.token(),request.password());
        boolean closed=current.optionalId().filter(owner::equals).isPresent();
        if(closed) cookies.clear(http,response);
        return Map.of("success",true,"sessionClosed",closed,
                "message","Parola a fost schimbată. Intră din nou în cont; toate sesiunile anterioare au fost închise.");
    }
}
