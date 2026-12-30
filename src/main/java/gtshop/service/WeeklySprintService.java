package gtshop.service;

import gtshop.game.Badge;
import gtshop.game.Economy;
import gtshop.game.SkillBank;
import gtshop.model.TxType;
import gtshop.model.UserProfile;
import gtshop.web.ApiException;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sprinturi Tehnice Saptamanale (luni 00:00 -> luni 00:00, Europe/Bucharest).
 * Progresul fiecarui pas se calculeaza direct din activitatile inregistrate pe server in saptamana curenta.
 */
@Service
public class WeeklySprintService {
    private static final LocalDate EPOCH_MONDAY = LocalDate.of(2026, 1, 5);

    private enum Kind { QUIZ, SKILL, BUG_HUNTER, WORDLE }

    private record StepDef(Kind kind, String title, int target, String href) {}

    private record SprintDef(String code, String title, String subtitle, String icon, List<StepDef> steps) {}

    private static final List<SprintDef> TEMPLATES = List.of(
            new SprintDef("FULLSTACK_PULSE", "Sprintul Full-Stack",
                    "Combină antrenamentul zilnic de quiz, traseele de skilluri, bug hunting și vocabularul tehnic.", "⚡",
                    List.of(
                            new StepDef(Kind.QUIZ, "Rezolvă quiz-uri tehnice zilnice", 2, "/activitati#quiz"),
                            new StepDef(Kind.SKILL, "Promovează un modul, laborator sau duel tehnic", 1, "/trasee"),
                            new StepDef(Kind.BUG_HUNTER, "Trimite o analiză Code Bug Hunter", 1, "/trasee#bughunter"),
                            new StepDef(Kind.WORDLE, "Finalizează o rundă Tech Wordle", 1, "/wordle"))),
            new SprintDef("APPSEC_SWEEP", "Sprintul AppSec & Arhitectură",
                    "Vânează vulnerabilități în cod, parcurge module tehnice și verifică-ți reflexele la quiz.", "🛡️",
                    List.of(
                            new StepDef(Kind.BUG_HUNTER, "Trimite analize Code Bug Hunter", 2, "/trasee#bughunter"),
                            new StepDef(Kind.QUIZ, "Rezolvă quiz-uri tehnice zilnice", 2, "/activitati#quiz"),
                            new StepDef(Kind.SKILL, "Promovează un modul, laborator sau duel tehnic", 1, "/trasee"))),
            new SprintDef("ALGO_WORDLE", "Sprintul Logică & Vocabular Tech",
                    "Descoperă termenii din Tech Wordle, răspunde la quiz-uri și vânează bug-uri.", "🧠",
                    List.of(
                            new StepDef(Kind.WORDLE, "Finalizează runde Tech Wordle", 2, "/wordle"),
                            new StepDef(Kind.QUIZ, "Rezolvă quiz-uri tehnice zilnice", 2, "/activitati#quiz"),
                            new StepDef(Kind.BUG_HUNTER, "Trimite o analiză Code Bug Hunter", 1, "/trasee#bughunter"))),
            new SprintDef("ARCHITECT_CLIMB", "Sprintul Arhitectului",
                    "Avansează pe traseele tehnice sau în arenă și menține ritmul la activitățile zilnice.", "🏛️",
                    List.of(
                            new StepDef(Kind.SKILL, "Promovează module, laboratoare sau dueluri tehnice", 2, "/trasee"),
                            new StepDef(Kind.BUG_HUNTER, "Trimite o analiză Code Bug Hunter", 1, "/trasee#bughunter"),
                            new StepDef(Kind.QUIZ, "Rezolvă quiz-uri tehnice zilnice", 2, "/activitati#quiz"))));

    private final JdbcTemplate jdbc;
    private final WalletService wallet;
    private final BadgeService badges;
    private final SkillBank skillBank;
    private final TimeService time;

    public WeeklySprintService(JdbcTemplate jdbc, WalletService wallet, BadgeService badges,
                               SkillBank skillBank, TimeService time) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.badges = badges;
        this.skillBank = skillBank;
        this.time = time;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> status(Optional<String> userId) {
        return computeStatus(userId.orElse(null));
    }

    @Transactional
    public Map<String, Object> claim(String userId) {
        UserProfile user = wallet.lock(userId);
        WalletService.requireVerified(user);
        LocalDate weekStart = time.weekStartDate();
        Map<String, Object> current = computeStatus(userId);
        if (Boolean.TRUE.equals(current.get("claimed"))) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_CLAIMED",
                    "Ai revendicat deja bonusul Sprintului Tehnic din această săptămână.");
        }
        if (!Boolean.TRUE.equals(current.get("completed"))) {
            throw new ApiException(HttpStatus.CONFLICT, "SPRINT_INCOMPLETE",
                    "Finalizează toți pașii sprintului săptămânal înainte de revendicare.");
        }
        String code = (String) current.get("code");
        int reward = Economy.WEEKLY_SPRINT_REWARD;
        int inserted = jdbc.update("""
                INSERT INTO weekly_sprint_claims (user_id, week_start, sprint_code, reward_points, claimed_at)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT (user_id, week_start) DO NOTHING
                """, userId, Date.valueOf(weekStart), code, reward, Timestamp.from(time.now()));
        if (inserted == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_CLAIMED",
                    "Ai revendicat deja bonusul Sprintului Tehnic din această săptămână.");
        }
        String title = (String) current.get("title");
        wallet.credit(user, reward, TxType.WEEKLY_SPRINT_REWARD, "Sprint săptămânal finalizat: " + title);
        List<Badge> unlocked = badges.evaluate(user, Badge.SPRINT_FINISHER);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("message", "Sprint finalizat! Ai câștigat +" + reward + " AP pentru „" + title + "”. ⚡");
        res.put("rewardPoints", reward);
        res.put("newBalance", user.getActivityPoints());
        res.put("badgesUnlocked", unlocked.stream().map(Badge::name).toList());
        res.put("sprint", computeStatus(userId));
        return res;
    }

    private Map<String, Object> computeStatus(String userId) {
        LocalDate weekStart = time.weekStartDate();
        LocalDate weekEndInclusive = weekStart.plusDays(6);
        Instant startTs = time.startOfWeek();
        Instant endTs = time.startOfNextWeek();
        long weekIdx = ChronoUnit.WEEKS.between(EPOCH_MONDAY, weekStart);
        SprintDef def = TEMPLATES.get(Math.floorMod(weekIdx, TEMPLATES.size()));

        Map<Kind, Integer> counts = userId == null ? Map.of() : loadCounts(userId, weekStart, weekEndInclusive, startTs, endTs);
        boolean claimed = userId != null && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM weekly_sprint_claims WHERE user_id = ? AND week_start = ?)",
                Boolean.class, userId, Date.valueOf(weekStart)));

        List<Map<String, Object>> steps = new ArrayList<>(def.steps().size());
        int doneSteps = 0;
        for (StepDef s : def.steps()) {
            int raw = counts.getOrDefault(s.kind(), 0);
            int cur = Math.min(s.target(), raw);
            boolean stepDone = cur >= s.target();
            if (stepDone) doneSteps++;
            Map<String, Object> sv = new LinkedHashMap<>();
            sv.put("kind", s.kind().name());
            sv.put("title", s.title());
            sv.put("current", cur);
            sv.put("target", s.target());
            sv.put("completed", stepDone);
            sv.put("href", s.href());
            steps.add(sv);
        }

        boolean allDone = doneSteps == def.steps().size();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("weekStart", weekStart.toString());
        out.put("endsAt", endTs);
        out.put("code", def.code());
        out.put("title", def.title());
        out.put("subtitle", def.subtitle());
        out.put("icon", def.icon());
        out.put("rewardPoints", Economy.WEEKLY_SPRINT_REWARD);
        out.put("completedSteps", doneSteps);
        out.put("totalSteps", def.steps().size());
        out.put("percent", (int) Math.round(doneSteps * 100.0 / def.steps().size()));
        out.put("completed", allDone);
        out.put("claimed", claimed);
        out.put("canClaim", userId != null && allDone && !claimed);
        out.put("steps", steps);
        return out;
    }

    private Map<Kind, Integer> loadCounts(String userId, LocalDate weekStart, LocalDate weekEnd, Instant startTs, Instant endTs) {
        Date dStart = Date.valueOf(weekStart);
        Date dEnd = Date.valueOf(weekEnd);
        Timestamp tStart = Timestamp.from(startTs);
        Timestamp tEnd = Timestamp.from(endTs);

        int quizzes = intVal(jdbc.queryForObject(
                "SELECT count(*) FROM quiz_attempts WHERE user_id = ? AND game_date >= ? AND game_date <= ?",
                Integer.class, userId, dStart, dEnd));
        int bugs = intVal(jdbc.queryForObject(
                "SELECT count(*) FROM bug_hunter_attempts WHERE user_id = ? AND game_date >= ? AND game_date <= ?",
                Integer.class, userId, dStart, dEnd));
        int wordle = intVal(jdbc.queryForObject(
                "SELECT count(*) FROM wordle_games WHERE user_id = ? AND game_date >= ? AND game_date <= ? AND status IN ('WON', 'LOST')",
                Integer.class, userId, weekStart.toString(), weekEnd.toString()));
        int skillWeek = intVal(jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM skill_module_completions WHERE user_id = ? AND completed_at >= ? AND completed_at < ?)
                     + (SELECT count(*) FROM architecture_lab_completions WHERE user_id = ? AND optimal AND completed_at >= ? AND completed_at < ?)
                     + (SELECT count(*) FROM tech_duels WHERE status = 'COMPLETED' AND (challenger_id = ? OR opponent_id = ?) AND completed_at >= ? AND completed_at < ?)
                """, Integer.class, userId, tStart, tEnd, userId, tStart, tEnd, userId, userId, tStart, tEnd));

        int totalModsLifetime = intVal(jdbc.queryForObject(
                "SELECT count(*) FROM skill_module_completions WHERE user_id = ?", Integer.class, userId));
        int totalLabsLifetime = intVal(jdbc.queryForObject(
                "SELECT count(*) FROM architecture_lab_completions WHERE user_id = ? AND optimal", Integer.class, userId));
        if (totalModsLifetime >= skillBank.totalModules() && totalLabsLifetime >= skillBank.labs().size()) {
            skillWeek = Math.max(skillWeek, 10);
        }

        return Map.of(Kind.QUIZ, quizzes, Kind.BUG_HUNTER, bugs, Kind.WORDLE, wordle, Kind.SKILL, skillWeek);
    }

    private static int intVal(Integer v) {
        return v == null ? 0 : v;
    }
}
