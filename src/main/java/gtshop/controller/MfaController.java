package gtshop.controller;

import gtshop.config.AppProperties;
import gtshop.dto.AuthResponse;
import gtshop.security.ClientIpResolver;
import gtshop.security.CurrentUser;
import gtshop.security.RateLimit;
import gtshop.service.AuthService;
import gtshop.service.MfaService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/mfa")
@Tag(name = "Two-factor authentication", description = "Coduri TOTP și coduri de recuperare")
public class MfaController {
    private final MfaService mfa;
    private final AuthService auth;
    private final CurrentUser currentUser;
    private final ClientIpResolver ipResolver;
    private final AppProperties props;

    public MfaController(MfaService mfa, AuthService auth, CurrentUser currentUser, ClientIpResolver ipResolver,
                         AppProperties props) {
        this.mfa = mfa;
        this.auth = auth;
        this.currentUser = currentUser;
        this.ipResolver = ipResolver;
        this.props = props;
    }

    public record PasswordRequest(@NotBlank(message = "Parola este obligatorie.") @Size(max = 128) String password) {}

    public record CodeRequest(@NotBlank(message = "Codul este obligatoriu.") @Size(max = 32) String code) {}

    public record PasswordCodeRequest(@NotBlank(message = "Parola este obligatorie.") @Size(max = 128) String password,
                                      @NotBlank(message = "Codul este obligatoriu.") @Size(max = 32) String code) {}

    public record VerifyRequest(@NotBlank @Size(max = 64) String challenge,
                                @NotBlank(message = "Codul este obligatoriu.") @Size(max = 32) String code) {}

    @GetMapping
    @Operation(summary = "Starea autentificării în doi pași pentru contul curent")
    public Map<String, Object> status() {
        var user = currentUser.require();
        return MfaService.statusMap(mfa.status(user.id()), user.mfa(), user.isAdmin() && props.isAdminMfaRequired());
    }

    @PostMapping("/setup")
    @RateLimit(name = "mfa-manage", limit = 10, windowSeconds = 3600)
    @Operation(summary = "Generează un secret TOTP neconfirmat (cere parola)")
    public MfaService.Setup setup(@Valid @RequestBody PasswordRequest request) {
        return mfa.startSetup(currentUser.requireId(), request.password());
    }

    @PostMapping("/enable")
    @RateLimit(name = "mfa-confirm", limit = 10, windowSeconds = 900)
    @Operation(summary = "Confirmă secretul cu un cod și primește codurile de recuperare")
    public Map<String, Object> enable(@Valid @RequestBody CodeRequest request) {
        var user = currentUser.require();
        var codes = mfa.enable(user.id(), user.sessionId(), request.code());
        return Map.of("success", true, "recoveryCodes", codes,
                "message", "Autentificarea în doi pași este activă. Păstrează codurile de recuperare într-un loc sigur.");
    }

    @PostMapping("/disable")
    @RateLimit(name = "mfa-manage", limit = 10, windowSeconds = 3600)
    @Operation(summary = "Dezactivează 2FA (cere parola și un cod valid)")
    public Map<String, Object> disable(@Valid @RequestBody PasswordCodeRequest request) {
        var user = currentUser.require();
        mfa.turnOff(user.id(), user.sessionId(), request.password(), request.code());
        return Map.of("success", true, "message", "Autentificarea în doi pași a fost dezactivată.");
    }

    @PostMapping("/recovery-codes")
    @RateLimit(name = "mfa-manage", limit = 10, windowSeconds = 3600)
    @Operation(summary = "Înlocuiește codurile de recuperare (cere parola și un cod valid)")
    public Map<String, Object> recoveryCodes(@Valid @RequestBody PasswordCodeRequest request) {
        var user = currentUser.require();
        var codes = mfa.newRecoveryCodes(user.id(), user.sessionId(), request.password(), request.code());
        return Map.of("success", true, "recoveryCodes", codes, "message", "Codurile vechi nu mai sunt valabile.");
    }

    @PostMapping("/verify")
    @RateLimit(name = "mfa-verify", limit = 10, windowSeconds = 300, scope = RateLimit.Scope.IP)
    @Operation(summary = "Al doilea pas al autentificării: cod TOTP sau cod de recuperare")
    public AuthResponse verify(@Valid @RequestBody VerifyRequest request, HttpServletRequest http) {
        return auth.verifyMfa(request.challenge(), request.code(), http.getHeader("User-Agent"), ipResolver.resolve(http));
    }
}
