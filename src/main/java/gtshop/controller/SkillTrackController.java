package gtshop.controller;

import gtshop.security.CurrentUser;
import gtshop.security.RateLimit;
import gtshop.service.SkillTrackService;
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
@RequestMapping("/api/skills")
@Tag(name = "Skill Tracks", description = "Arborele de skilluri tehnice și provocarea zilnică Code Bug Hunter")
public class SkillTrackController {
    private final SkillTrackService skills;
    private final CurrentUser currentUser;

    public SkillTrackController(SkillTrackService skills, CurrentUser currentUser) {
        this.skills = skills;
        this.currentUser = currentUser;
    }

    public record ModuleSubmission(String version, List<Integer> answers) {}

    public record BugHunterSubmission(String challengeId, String version, Integer line, Integer fixIndex) {}

    public record LabSubmission(String version, Integer optionIndex) {}

    @GetMapping
    @RateLimit(name = "skills-read", limit = 120, windowSeconds = 60, scope = RateLimit.Scope.IP)
    @Operation(summary = "Arborele de skilluri tehnice, laboratoarele de arhitectură și Code Bug Hunter")
    public Map<String, Object> overview() {
        return skills.overview(currentUser.optionalId());
    }

    @GetMapping("/labs/{id}")
    @RateLimit(name = "skills-read", limit = 120, windowSeconds = 60, scope = RateLimit.Scope.IP)
    @Operation(summary = "Detaliile unui scenariu din Laboratorul de Arhitectură")
    public Map<String, Object> lab(@PathVariable String id) {
        return skills.labDetail(id, currentUser.optionalId());
    }

    @PostMapping("/labs/{id}/submit")
    @RateLimit(name = "skills-submit", limit = 20, windowSeconds = 60)
    @Operation(summary = "Evaluează decizia arhitecturală și acordă recompensa la prima soluție optimă")
    public Map<String, Object> submitLab(@PathVariable String id, @RequestBody LabSubmission body) {
        return skills.submitLab(currentUser.requireId(), id,
                body == null ? null : body.version(), body == null ? null : body.optionIndex());
    }

    @GetMapping("/modules/{id}")
    @RateLimit(name = "skills-read", limit = 120, windowSeconds = 60, scope = RateLimit.Scope.IP)
    @Operation(summary = "Notele de studiu și întrebările unui modul tehnic")
    public Map<String, Object> module(@PathVariable String id) {
        return skills.moduleDetail(id, currentUser.optionalId());
    }

    @PostMapping("/modules/{id}/submit")
    @RateLimit(name = "skills-submit", limit = 20, windowSeconds = 60)
    @Operation(summary = "Verifică răspunsurile modulului și acordă recompensa la prima promovare")
    public Map<String, Object> submitModule(@PathVariable String id, @RequestBody ModuleSubmission body) {
        return skills.submitModule(currentUser.requireId(), id,
                body == null ? null : body.version(), body == null ? null : body.answers());
    }

    @GetMapping("/bug-hunter")
    @RateLimit(name = "skills-read", limit = 120, windowSeconds = 60, scope = RateLimit.Scope.IP)
    @Operation(summary = "Snippet-ul zilei pentru Code Bug Hunter")
    public Map<String, Object> bugHunter() {
        return skills.bugHunterState(currentUser.optionalId());
    }

    @PostMapping("/bug-hunter/submit")
    @RateLimit(name = "bug-hunter-submit", limit = 15, windowSeconds = 60)
    @Operation(summary = "Trimite linia suspectă și remedierea aleasă pentru Code Bug Hunter")
    public Map<String, Object> submitBugHunter(@RequestBody BugHunterSubmission body) {
        return skills.submitBugHunter(currentUser.requireId(),
                body == null ? null : body.challengeId(),
                body == null ? null : body.version(),
                body == null ? null : body.line(),
                body == null ? null : body.fixIndex());
    }
}
