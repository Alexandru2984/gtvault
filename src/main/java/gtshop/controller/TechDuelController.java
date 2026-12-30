package gtshop.controller;

import gtshop.security.CurrentUser;
import gtshop.security.RateLimit;
import gtshop.service.TechDuelService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/duels")
@Tag(name = "Tech Duels", description = "Dueluri tehnice asincrone 1v1 pe 5 întrebări cronometrate")
public class TechDuelController {
    private final TechDuelService duels;
    private final CurrentUser currentUser;

    public TechDuelController(TechDuelService duels, CurrentUser currentUser) {
        this.duels = duels;
        this.currentUser = currentUser;
    }

    public record StartRequest(String trackId, String targetOpponentId) {}

    public record SubmitRequest(List<Integer> answers) {}

    @GetMapping
    @RateLimit(name = "duels-read", limit = 120, windowSeconds = 60, scope = RateLimit.Scope.IP)
    @Operation(summary = "Provocările deschise în arenă și istoricul propriu de dueluri")
    public Map<String, Object> lobby() {
        return duels.lobby(currentUser.optionalId());
    }

    @GetMapping("/{id}")
    @RateLimit(name = "duels-read", limit = 120, windowSeconds = 60, scope = RateLimit.Scope.IP)
    @Operation(summary = "Starea unui duel și întrebările pentru jucătorul activ")
    public Map<String, Object> detail(@PathVariable String id) {
        return duels.detail(id, currentUser.optionalId());
    }

    @PostMapping("/start")
    @RateLimit(name = "duels-write", limit = 15, windowSeconds = 60)
    @Operation(summary = "Lansează un nou Tech Duel 1v1 și primește cele 5 întrebări")
    public Map<String, Object> start(@RequestBody(required = false) StartRequest body) {
        return duels.startDuel(currentUser.requireId(),
                body == null ? null : body.trackId(),
                body == null ? null : body.targetOpponentId());
    }

    @PostMapping("/{id}/accept")
    @RateLimit(name = "duels-write", limit = 15, windowSeconds = 60)
    @Operation(summary = "Acceptă o provocare deschisă din arenă")
    public Map<String, Object> accept(@PathVariable String id) {
        return duels.acceptDuel(currentUser.requireId(), id);
    }

    @PostMapping("/{id}/submit")
    @RateLimit(name = "duels-write", limit = 20, windowSeconds = 60)
    @Operation(summary = "Trimite răspunsurile pentru runda proprie a duelului")
    public Map<String, Object> submit(@PathVariable String id, @RequestBody SubmitRequest body) {
        return duels.submitDuel(currentUser.requireId(), id, body == null ? null : body.answers());
    }
}
