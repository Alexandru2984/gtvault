package gtshop.controller;

import gtshop.security.CurrentUser;
import gtshop.service.LeaderboardService;
import gtshop.service.SeasonService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/leaderboard")
@Tag(name = "Leaderboard", description = "Clasamente pe săptămână, lună, all-time și streak")
public class LeaderboardController {
    private final LeaderboardService leaderboard;
    private final CurrentUser currentUser;
    private final SeasonService seasons;

    public LeaderboardController(LeaderboardService leaderboard, CurrentUser currentUser, SeasonService seasons) {
        this.leaderboard = leaderboard;
        this.currentUser = currentUser;
        this.seasons = seasons;
    }

    @GetMapping("/seasons")
    @Operation(summary = "Sezonul curent, premiile și podiumurile ultimelor 12 sezoane")
    public Map<String, Object> seasons() {
        return seasons.overview(currentUser.optionalId());
    }

    @GetMapping("/seasons/{id}")
    @Operation(summary = "Clasamentul final al unui sezon închis (AAAA-LL)")
    public Map<String, Object> season(@PathVariable String id) {
        return seasons.season(id);
    }

    @GetMapping
    @Operation(summary = "Clasament: period = week | month | all | streak")
    public Map<String, Object> get(@RequestParam(defaultValue = "week") String period,
                                   @RequestParam(defaultValue = "20") int limit) {
        return leaderboard.leaderboard(period, limit, currentUser.optionalId());
    }
}
