package gtshop.service;

import gtshop.game.Badge;
import gtshop.game.Economy;
import gtshop.game.QuestCatalog.Action;
import gtshop.game.SkillBank;
import gtshop.game.SkillBank.ArchLab;
import gtshop.game.SkillBank.ArchLabOption;
import gtshop.game.SkillBank.PreparedArchLab;
import gtshop.game.SkillBank.PreparedBug;
import gtshop.game.SkillBank.PreparedModule;
import gtshop.game.SkillBank.PreparedQuestion;
import gtshop.game.SkillBank.SkillModule;
import gtshop.game.SkillBank.SkillTrack;
import gtshop.model.TxType;
import gtshop.model.UserProfile;
import gtshop.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Arborele de Skilluri Tehnice și provocarea zilnică Code Bug Hunter.
 * Progresul, deblocarea secvențială pe niveluri și recompensele sunt verificate exclusiv pe server.
 */
@Service
public class SkillTrackService {
    static final String DAILY_MODULES_COUNTER = "SKILL_MODULES_REWARDED";

    private final SkillBank bank;
    private final JdbcTemplate jdbc;
    private final WalletService wallet;
    private final DailyCounterService counters;
    private final BadgeService badges;
    private final QuestService quests;
    private final NotificationService notifications;
    private final TimeService time;

    public SkillTrackService(SkillBank bank, JdbcTemplate jdbc, WalletService wallet, DailyCounterService counters,
                             BadgeService badges, QuestService quests, NotificationService notifications,
                             TimeService time) {
        this.bank = bank;
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.counters = counters;
        this.badges = badges;
        this.quests = quests;
        this.notifications = notifications;
        this.time = time;
    }

    private record Completion(String moduleId, String trackId, int score, int total, int rewardPoints, Instant completedAt) {}

    // ------------------------------------------------------------------ prezentare generala & profil public

    @Transactional(readOnly = true)
    public Map<String, Object> overview(Optional<String> userId) {
        Map<String, Completion> completions = userId.map(this::loadCompletions).orElse(Map.of());
        Map<String, Integer> bugWinsByTrack = userId.map(this::loadBugWinsByTrack).orElse(Map.of());
        Map<String, Boolean> labOptimalById = userId.map(this::loadLabOptimalById).orElse(Map.of());
        Map<String, Integer> completedByTrack = new HashMap<>();
        List<Map<String, Object>> trackViews = new ArrayList<>();
        int completedTotal = 0;
        String dominantTrackId = null;
        int bestTrackScore = -1;

        for (SkillTrack t : bank.tracks()) {
            List<Map<String, Object>> mods = new ArrayList<>();
            int trackCompleted = 0;
            int trackSkillXp = bugWinsByTrack.getOrDefault(t.id(), 0) * 40;
            boolean prevDone = true;
            for (SkillModule m : t.modules()) {
                Completion c = completions.get(m.id());
                boolean done = c != null;
                boolean unlocked = prevDone;
                if (done) {
                    trackCompleted++;
                    completedTotal++;
                    trackSkillXp += m.rewardPoints();
                }
                Map<String, Object> mv = new LinkedHashMap<>();
                mv.put("id", m.id());
                mv.put("tier", m.tier());
                mv.put("tierLabel", m.tierLabel());
                mv.put("title", m.title());
                mv.put("summary", m.summary());
                mv.put("topics", m.topics());
                mv.put("rewardPoints", m.rewardPoints());
                mv.put("passScore", m.passScore());
                mv.put("totalQuestions", m.questions().size());
                mv.put("unlocked", unlocked);
                mv.put("completed", done);
                mv.put("score", done ? c.score() : null);
                mv.put("completedAt", done ? c.completedAt() : null);
                mods.add(mv);
                prevDone = done;
            }
            completedByTrack.put(t.id(), trackCompleted);
            ArchLab trackLab = bank.labs().stream().filter(l -> l.trackId().equals(t.id())).findFirst().orElse(null);
            boolean labDone = trackLab != null && Boolean.TRUE.equals(labOptimalById.get(trackLab.id()));
            if (labDone && trackLab != null) {
                trackSkillXp += trackLab.rewardPoints();
            }
            if (trackCompleted == t.modules().size()) {
                trackSkillXp += t.trackBonus();
            }
            if (trackSkillXp > bestTrackScore && (trackCompleted > 0 || bugWinsByTrack.getOrDefault(t.id(), 0) > 0 || labDone)) {
                bestTrackScore = trackSkillXp;
                dominantTrackId = t.id();
            }
            int mastery = (int) Math.round(trackCompleted * 100.0 / t.modules().size());
            boolean mastered = trackCompleted == t.modules().size();
            Map<String, Object> tv = new LinkedHashMap<>();
            tv.put("id", t.id());
            tv.put("title", t.title());
            tv.put("subtitle", t.subtitle());
            tv.put("icon", t.icon());
            tv.put("color", t.color());
            tv.put("guildId", t.guildId());
            tv.put("trackBonus", t.trackBonus());
            tv.put("completedModules", trackCompleted);
            tv.put("totalModules", t.modules().size());
            tv.put("masteryPercent", mastery);
            tv.put("level", trackCompleted);
            tv.put("rankTitle", rankTitle(trackCompleted));
            tv.put("skillXp", trackSkillXp);
            tv.put("bugHunterSolves", bugWinsByTrack.getOrDefault(t.id(), 0));
            tv.put("mastered", mastered);
            tv.put("labId", trackLab == null ? null : trackLab.id());
            tv.put("labUnlocked", trackCompleted >= 1);
            tv.put("labCompleted", labDone);
            tv.put("certificateUnlocked", trackCompleted >= 1);
            tv.put("certificateArchitect", mastered && labDone);
            tv.put("certificateCode", userId.isPresent() && trackCompleted >= 1
                    ? certCode(userId.get(), t.id(), trackCompleted, labDone) : null);
            tv.put("modules", mods);
            trackViews.add(tv);
        }

        List<Map<String, Object>> labViews = new ArrayList<>();
        int labsSolved = 0;
        for (ArchLab lab : bank.labs()) {
            SkillTrack t = bank.track(lab.trackId());
            int trackDone = completedByTrack.getOrDefault(lab.trackId(), 0);
            boolean done = Boolean.TRUE.equals(labOptimalById.get(lab.id()));
            if (done) labsSolved++;
            Map<String, Object> lv = new LinkedHashMap<>();
            lv.put("id", lab.id());
            lv.put("trackId", lab.trackId());
            lv.put("trackTitle", t == null ? lab.trackId() : t.title());
            lv.put("trackIcon", t == null ? "🏛️" : t.icon());
            lv.put("trackColor", t == null ? "#244bea" : t.color());
            lv.put("title", lab.title());
            lv.put("scenario", lab.scenario());
            lv.put("constraints", lab.constraints());
            lv.put("rewardPoints", lab.rewardPoints());
            lv.put("unlocked", trackDone >= 1);
            lv.put("completed", done);
            labViews.add(lv);
        }

        int dailyUsed = userId.map(id -> counters.get(id, DAILY_MODULES_COUNTER)).orElse(0);
        int bugSolves = bugWinsByTrack.values().stream().mapToInt(Integer::intValue).sum();
        SkillTrack dominant = dominantTrackId == null ? null : bank.track(dominantTrackId);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("completedModules", completedTotal);
        summary.put("totalModules", bank.totalModules());
        summary.put("masteryPercent", bank.totalModules() == 0 ? 0 : (int) Math.round(completedTotal * 100.0 / bank.totalModules()));
        summary.put("dailyRewardLimit", Economy.SKILL_MODULES_PER_DAY);
        summary.put("dailyRewardsLeft", Math.max(0, Economy.SKILL_MODULES_PER_DAY - dailyUsed));
        summary.put("bugHunterSolves", bugSolves);
        summary.put("archLabsSolved", labsSolved);
        summary.put("totalArchLabs", bank.labs().size());
        summary.put("dominantTrack", dominant == null ? null
                : Map.of("id", dominant.id(), "title", dominant.title(), "icon", dominant.icon(), "color", dominant.color(), "guildId", dominant.guildId()));

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("tracks", trackViews);
        res.put("labs", labViews);
        res.put("summary", summary);
        res.put("bugHunter", bugHunterState(userId));
        return res;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> publicSummary(String userId) {
        Map<String, Completion> completions = loadCompletions(userId);
        Map<String, Integer> bugWins = loadBugWinsByTrack(userId);
        List<Map<String, Object>> tracks = new ArrayList<>();
        int completedTotal = 0;
        String dominantId = null;
        int bestXp = -1;
        for (SkillTrack t : bank.tracks()) {
            int done = 0;
            int xp = bugWins.getOrDefault(t.id(), 0) * 40;
            for (SkillModule m : t.modules()) {
                if (completions.containsKey(m.id())) {
                    done++;
                    completedTotal++;
                    xp += m.rewardPoints();
                }
            }
            if (done == t.modules().size()) xp += t.trackBonus();
            if (xp > bestXp && (done > 0 || bugWins.getOrDefault(t.id(), 0) > 0)) {
                bestXp = xp;
                dominantId = t.id();
            }
            Map<String, Object> tv = new LinkedHashMap<>();
            tv.put("id", t.id());
            tv.put("title", t.title());
            tv.put("icon", t.icon());
            tv.put("color", t.color());
            tv.put("level", done);
            tv.put("totalModules", t.modules().size());
            tv.put("rankTitle", rankTitle(done));
            tv.put("masteryPercent", (int) Math.round(done * 100.0 / t.modules().size()));
            tv.put("skillXp", xp);
            tracks.add(tv);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("completedModules", completedTotal);
        out.put("totalModules", bank.totalModules());
        out.put("bugHunterWins", bugWins.values().stream().mapToInt(Integer::intValue).sum());
        out.put("archLabsSolved", loadLabOptimalById(userId).values().stream().filter(Boolean::booleanValue).count());
        out.put("dominantTrackId", dominantId);
        out.put("tracks", tracks);
        return out;
    }

    private static String rankTitle(int level) {
        return switch (level) {
            case 0 -> "Explorator";
            case 1 -> "Inițiat";
            case 2 -> "Practicant";
            default -> "Arhitect";
        };
    }

    // ------------------------------------------------------------------ modul individual

    @Transactional(readOnly = true)
    public Map<String, Object> moduleDetail(String moduleId, Optional<String> userId) {
        PreparedModule pm = bank.prepareModule(moduleId, userId.orElse("public"));
        if (pm == null) {
            throw ApiException.notFound("Modulul tehnic nu a fost găsit.");
        }
        Map<String, Completion> completions = userId.map(this::loadCompletions).orElse(Map.of());
        boolean unlocked = isUnlocked(pm.track(), pm.module(), completions);
        Completion existing = completions.get(pm.module().id());

        List<Map<String, Object>> questions = pm.questions().stream().map(q -> {
            Map<String, Object> qm = new LinkedHashMap<>();
            qm.put("id", q.id());
            qm.put("question", q.question());
            qm.put("options", q.options());
            return qm;
        }).toList();

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("trackId", pm.track().id());
        res.put("trackTitle", pm.track().title());
        res.put("trackIcon", pm.track().icon());
        res.put("trackColor", pm.track().color());
        res.put("id", pm.module().id());
        res.put("tier", pm.module().tier());
        res.put("tierLabel", pm.module().tierLabel());
        res.put("title", pm.module().title());
        res.put("summary", pm.module().summary());
        res.put("topics", pm.module().topics());
        res.put("takeaways", pm.module().takeaways());
        res.put("rewardPoints", pm.module().rewardPoints());
        res.put("trackBonus", pm.module().tier() == pm.track().modules().size() ? pm.track().trackBonus() : 0);
        res.put("passScore", pm.module().passScore());
        res.put("totalQuestions", pm.questions().size());
        res.put("version", pm.version());
        res.put("unlocked", unlocked);
        res.put("completed", existing != null);
        res.put("requiresLogin", userId.isEmpty());
        res.put("questions", questions);
        return res;
    }

    @Transactional
    public Map<String, Object> submitModule(String userId, String moduleId, String version, List<Integer> answers) {
        UserProfile user = wallet.lock(userId);
        PreparedModule pm = bank.prepareModule(moduleId, userId);
        if (pm == null) {
            throw ApiException.notFound("Modulul tehnic nu a fost găsit.");
        }
        if (version == null || !version.equals(pm.version())) {
            throw new ApiException(HttpStatus.CONFLICT, "MODULE_CHANGED",
                    "Conținutul modulului s-a actualizat. Reîncarcă modulul înainte de trimitere.");
        }
        if (answers == null || answers.size() != pm.questions().size()) {
            throw ApiException.badRequest("Răspunde la toate întrebările modulului.");
        }
        for (int i = 0; i < answers.size(); i++) {
            Integer pick = answers.get(i);
            if (pick == null || pick < 0 || pick >= pm.questions().get(i).options().size()) {
                throw ApiException.badRequest("Una dintre variantele selectate nu este validă.");
            }
        }
        Map<String, Completion> completions = loadCompletions(userId);
        if (!isUnlocked(pm.track(), pm.module(), completions)) {
            throw new ApiException(HttpStatus.CONFLICT, "MODULE_LOCKED",
                    "Finalizează mai întâi nivelul anterior din traseul „" + pm.track().title() + "”.");
        }

        int score = 0;
        List<Map<String, Object>> results = new ArrayList<>(pm.questions().size());
        for (int i = 0; i < pm.questions().size(); i++) {
            PreparedQuestion q = pm.questions().get(i);
            int picked = answers.get(i);
            boolean ok = picked == q.correctIndex();
            if (ok) score++;
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", q.id());
            r.put("pickedIndex", picked);
            r.put("correctIndex", q.correctIndex());
            r.put("correct", ok);
            r.put("explanation", q.explanation());
            results.add(r);
        }

        boolean passed = score >= pm.module().passScore();
        boolean alreadyCompleted = completions.containsKey(pm.module().id());
        int rewardPoints = 0;
        int trackBonus = 0;
        boolean trackMasteredNow = false;
        List<Badge> unlockedBadges = List.of();

        if (passed && !alreadyCompleted) {
            counters.consume(userId, DAILY_MODULES_COUNTER, 1, Economy.SKILL_MODULES_PER_DAY,
                    "Poți revendica recompense pentru cel mult " + Economy.SKILL_MODULES_PER_DAY
                            + " module noi pe zi. Revino mâine pentru următorul modul!");
            Instant now = time.now();
            boolean completesTrack = pm.track().modules().stream()
                    .allMatch(m -> m.id().equals(pm.module().id()) || completions.containsKey(m.id()));
            trackBonus = completesTrack ? pm.track().trackBonus() : 0;
            rewardPoints = pm.module().rewardPoints() + trackBonus;
            int inserted = jdbc.update("""
                    INSERT INTO skill_module_completions (user_id, track_id, module_id, score, total_questions, reward_points, completed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (user_id, module_id) DO NOTHING
                    """, userId, pm.track().id(), pm.module().id(), score, pm.questions().size(), rewardPoints, Timestamp.from(now));
            if (inserted == 1) {
                trackMasteredNow = completesTrack;
                String desc = "Modul skill finalizat: " + pm.module().title()
                        + (trackBonus > 0 ? " (+bonus arhitect traseu " + pm.track().title() + ")" : "");
                wallet.credit(user, rewardPoints, TxType.SKILL_TRACK_REWARD, desc);
                quests.track(user, Action.SOLVE_QUIZ, 1);
                if (score == pm.questions().size()) {
                    quests.track(user, Action.CORRECT_QUIZ, 1);
                }
                unlockedBadges = badges.evaluate(user, Badge.SKILL_INITIATE, Badge.POLYGLOT_ARCHITECT, Badge.SKILL_GRANDMASTER);
                if (trackMasteredNow) {
                    notifications.notify(userId, "SKILL", "Traseu stăpânit: " + pm.track().title() + " " + pm.track().icon(),
                            "Ai atins rangul de Arhitect și ai primit bonusul de +" + trackBonus + " AP!", pm.track().icon(), "#/trasee");
                }
            } else {
                rewardPoints = 0;
                trackBonus = 0;
                alreadyCompleted = true;
            }
        } else if (passed && alreadyCompleted) {
            jdbc.update("""
                    UPDATE skill_module_completions SET score = greatest(score, ?)
                    WHERE user_id = ? AND module_id = ?
                    """, score, userId, pm.module().id());
        }

        String msg;
        if (!passed) {
            msg = "Scor " + score + "/" + pm.questions().size() + " — ai nevoie de cel puțin " + pm.module().passScore()
                    + " răspunsuri corecte. Recitește explicațiile și încearcă din nou!";
        } else if (rewardPoints > 0) {
            msg = trackMasteredNow
                    ? "Felicitări, Arhitect! Modul promovat (" + score + "/" + pm.questions().size() + ") și traseu complet: +" + rewardPoints + " AP!"
                    : "Modul promovat (" + score + "/" + pm.questions().size() + ")! Ai câștigat +" + rewardPoints + " AP.";
        } else {
            msg = "Recapitulare reușită (" + score + "/" + pm.questions().size() + ")! Recompensa acestui modul a fost deja revendicată.";
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("passed", passed);
        res.put("alreadyCompleted", alreadyCompleted);
        res.put("score", score);
        res.put("totalQuestions", pm.questions().size());
        res.put("passScore", pm.module().passScore());
        res.put("rewardPoints", rewardPoints);
        res.put("trackBonus", trackBonus);
        res.put("trackMastered", trackMasteredNow);
        res.put("results", results);
        res.put("message", msg);
        res.put("newBalance", user.getActivityPoints());
        res.put("badgesUnlocked", unlockedBadges.stream().map(Badge::name).toList());
        return res;
    }

    private static boolean isUnlocked(SkillTrack track, SkillModule module, Map<String, Completion> completions) {
        if (module.tier() <= 1) return true;
        for (SkillModule m : track.modules()) {
            if (m.tier() < module.tier() && !completions.containsKey(m.id())) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ Code Bug Hunter

    @Transactional(readOnly = true)
    public Map<String, Object> bugHunterState(Optional<String> userId) {
        LocalDate today = time.today();
        Integer solversToday = jdbc.queryForObject(
                "SELECT count(*) FROM bug_hunter_attempts WHERE game_date = ? AND solved", Integer.class, Date.valueOf(today));
        Optional<Map<String, Object>> existing = userId.flatMap(id -> findBugAttempt(id, today));
        if (existing.isPresent()) {
            Map<String, Object> row = existing.get();
            String cid = (String) row.get("challenge_id");
            PreparedBug pb = bank.bugById(cid, userId.get(), today);
            if (pb == null) pb = bank.bugFor(userId.get(), today);
            SkillTrack track = bank.track(pb.source().trackId());
            Map<String, Object> r = baseBugMap(pb, track, today, solversToday == null ? 0 : solversToday, false);
            r.put("alreadyPlayed", true);
            r.put("solved", row.get("solved"));
            r.put("selectedLine", ((Number) row.get("selected_line")).intValue());
            r.put("buggyLine", ((Number) row.get("buggy_line")).intValue());
            r.put("selectedFix", ((Number) row.get("selected_fix")).intValue());
            r.put("correctFix", ((Number) row.get("correct_fix")).intValue());
            r.put("rewardPoints", ((Number) row.get("reward_points")).intValue());
            r.put("explanation", pb.source().explanation());
            return r;
        }
        PreparedBug pb = bank.bugFor(userId.orElse("public"), today);
        SkillTrack track = bank.track(pb.source().trackId());
        Map<String, Object> r = baseBugMap(pb, track, today, solversToday == null ? 0 : solversToday, userId.isEmpty());
        r.put("alreadyPlayed", false);
        return r;
    }

    private Map<String, Object> baseBugMap(PreparedBug pb, SkillTrack track, LocalDate today, int solversToday, boolean requiresLogin) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("challengeId", pb.source().id());
        r.put("version", pb.version());
        r.put("trackId", pb.source().trackId());
        r.put("trackTitle", track == null ? pb.source().trackId() : track.title());
        r.put("trackIcon", track == null ? "🐞" : track.icon());
        r.put("language", pb.source().language());
        r.put("severity", pb.source().severity());
        r.put("title", pb.source().title());
        r.put("context", pb.source().context());
        r.put("lines", pb.source().lines());
        r.put("fixes", pb.fixes());
        r.put("fullReward", Economy.BUG_HUNTER_FULL_REWARD);
        r.put("partialReward", Economy.BUG_HUNTER_PARTIAL_REWARD);
        r.put("requiresLogin", requiresLogin);
        r.put("todayDate", today.toString());
        r.put("resetsAt", time.startOfTomorrow());
        r.put("solversToday", solversToday);
        return r;
    }

    @Transactional
    public Map<String, Object> submitBugHunter(String userId, String challengeId, String version, Integer line, Integer fixIndex) {
        UserProfile user = wallet.lock(userId);
        LocalDate today = time.today();
        if (findBugAttempt(userId, today).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_ANSWERED",
                    "Ai trimis deja analiza Code Bug Hunter de azi. Revino mâine pentru un nou snippet!");
        }
        PreparedBug pb = bank.bugFor(userId, today);
        if ((challengeId != null && !challengeId.equals(pb.source().id()))
                || (version != null && !version.equals(pb.version()))) {
            throw new ApiException(HttpStatus.CONFLICT, "CHALLENGE_CHANGED",
                    "Provocarea zilei s-a schimbat. Reîncarcă pagina.");
        }
        if (line == null || line < 1 || line > pb.source().lines().size()) {
            throw ApiException.badRequest("Selectează linia din cod care conține problema (1–" + pb.source().lines().size() + ").");
        }
        if (fixIndex == null || fixIndex < 0 || fixIndex >= pb.fixes().size()) {
            throw ApiException.badRequest("Alege remedierea propusă.");
        }

        boolean exactLine = line == pb.source().buggyLine();
        boolean exactFix = fixIndex == pb.correctFix();
        boolean solved = exactLine && exactFix;
        int reward = solved ? Economy.BUG_HUNTER_FULL_REWARD : (exactFix ? Economy.BUG_HUNTER_PARTIAL_REWARD : 0);

        jdbc.update("""
                INSERT INTO bug_hunter_attempts (user_id, game_date, challenge_id, track_id, title, language,
                    selected_line, buggy_line, selected_fix, correct_fix, solved, reward_points, completed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, userId, Date.valueOf(today), pb.source().id(), pb.source().trackId(), pb.source().title(),
                pb.source().language(), line, pb.source().buggyLine(), fixIndex, pb.correctFix(), solved, reward,
                Timestamp.from(time.now()));

        quests.track(user, Action.HUNT_BUG, 1);
        List<Badge> unlocked = List.of();
        if (reward > 0) {
            wallet.credit(user, reward, TxType.BUG_HUNTER_REWARD,
                    (solved ? "Bug vânat complet: " : "Remediere identificată: ") + pb.source().title());
            unlocked = badges.evaluate(user, Badge.BUG_HUNTER, Badge.ZERO_DAY_DEFENDER);
        }

        String msg = solved
                ? "Lovitură precisă! Linia " + pb.source().buggyLine() + " și remedierea corectă: +" + reward + " AP! 🐞"
                : exactFix
                ? "Remediere corectă! Problema era pe linia " + pb.source().buggyLine() + ": +" + reward + " AP."
                : exactLine
                ? "Ai găsit linia " + pb.source().buggyLine() + ", dar remedierea optimă era alta. Vezi explicația!"
                : "Problema se afla pe linia " + pb.source().buggyLine() + ". Citește explicația și revino mâine!";

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("solved", solved);
        res.put("exactLine", exactLine);
        res.put("exactFix", exactFix);
        res.put("selectedLine", line);
        res.put("buggyLine", pb.source().buggyLine());
        res.put("selectedFix", fixIndex);
        res.put("correctFix", pb.correctFix());
        res.put("rewardPoints", reward);
        res.put("explanation", pb.source().explanation());
        res.put("message", msg);
        res.put("newBalance", user.getActivityPoints());
        res.put("badgesUnlocked", unlocked.stream().map(Badge::name).toList());
        return res;
    }

    // ------------------------------------------------------------------ interogari interne

    private Map<String, Completion> loadCompletions(String userId) {
        Map<String, Completion> map = new LinkedHashMap<>();
        jdbc.query("""
                SELECT module_id, track_id, score, total_questions, reward_points, completed_at
                FROM skill_module_completions WHERE user_id = ?
                """, rs -> {
            map.put(rs.getString("module_id"), new Completion(rs.getString("module_id"), rs.getString("track_id"),
                    rs.getInt("score"), rs.getInt("total_questions"), rs.getInt("reward_points"),
                    rs.getTimestamp("completed_at").toInstant()));
        }, userId);
        return map;
    }

    private Map<String, Integer> loadBugWinsByTrack(String userId) {
        Map<String, Integer> map = new HashMap<>();
        jdbc.query("SELECT track_id, count(*) AS c FROM bug_hunter_attempts WHERE user_id = ? AND solved GROUP BY track_id",
                rs -> {
                    map.put(rs.getString("track_id"), rs.getInt("c"));
                }, userId);
        return map;
    }

    private Optional<Map<String, Object>> findBugAttempt(String userId, LocalDate day) {
        var rows = jdbc.queryForList("""
                SELECT challenge_id, selected_line, buggy_line, selected_fix, correct_fix, solved, reward_points
                FROM bug_hunter_attempts WHERE user_id = ? AND game_date = ?
                """, userId, Date.valueOf(day));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    // ------------------------------------------------------------------ Laborator de Arhitectura (System Design)

    @Transactional(readOnly = true)
    public Map<String, Object> labDetail(String labId, Optional<String> userId) {
        PreparedArchLab pl = bank.prepareLab(labId, userId.orElse("public"));
        if (pl == null) {
            throw ApiException.notFound("Scenariul de arhitectură nu a fost găsit.");
        }
        Map<String, Completion> completions = userId.map(this::loadCompletions).orElse(Map.of());
        boolean unlocked = pl.track().modules().stream().anyMatch(m -> completions.containsKey(m.id()));
        boolean completed = userId.map(uid -> Boolean.TRUE.equals(loadLabOptimalById(uid).get(pl.source().id()))).orElse(false);

        List<Map<String, Object>> opts = new ArrayList<>(pl.options().size());
        for (int i = 0; i < pl.options().size(); i++) {
            ArchLabOption opt = pl.options().get(i);
            Map<String, Object> om = new LinkedHashMap<>();
            om.put("index", i);
            om.put("label", opt.label());
            if (completed) {
                om.put("tradeoff", opt.tradeoff());
                om.put("optimal", i == pl.optimalIndex());
            }
            opts.add(om);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", pl.source().id());
        res.put("trackId", pl.track().id());
        res.put("trackTitle", pl.track().title());
        res.put("trackIcon", pl.track().icon());
        res.put("trackColor", pl.track().color());
        res.put("title", pl.source().title());
        res.put("scenario", pl.source().scenario());
        res.put("constraints", pl.source().constraints());
        res.put("rewardPoints", pl.source().rewardPoints());
        res.put("version", pl.version());
        res.put("unlocked", unlocked);
        res.put("completed", completed);
        res.put("optimalIndex", completed ? pl.optimalIndex() : null);
        res.put("requiresLogin", userId.isEmpty());
        res.put("options", opts);
        return res;
    }

    @Transactional
    public Map<String, Object> submitLab(String userId, String labId, String version, Integer optionIndex) {
        UserProfile user = wallet.lock(userId);
        WalletService.requireVerified(user);
        PreparedArchLab pl = bank.prepareLab(labId, userId);
        if (pl == null) {
            throw ApiException.notFound("Scenariul de arhitectură nu a fost găsit.");
        }
        if (version == null || !version.equals(pl.version())) {
            throw new ApiException(HttpStatus.CONFLICT, "LAB_CHANGED",
                    "Scenariul s-a actualizat. Reîncarcă dialogul înainte de trimitere.");
        }
        if (optionIndex == null || optionIndex < 0 || optionIndex >= pl.options().size()) {
            throw ApiException.badRequest("Selectează una dintre arhitecturile propuse.");
        }
        Map<String, Completion> completions = loadCompletions(userId);
        boolean unlocked = pl.track().modules().stream().anyMatch(m -> completions.containsKey(m.id()));
        if (!unlocked) {
            throw new ApiException(HttpStatus.CONFLICT, "LAB_LOCKED",
                    "Promovează mai întâi cel puțin Nivelul 1 (Inițiat) din traseul „" + pl.track().title() + "”.");
        }

        boolean optimal = optionIndex == pl.optimalIndex();
        boolean alreadyOptimal = Boolean.TRUE.equals(loadLabOptimalById(userId).get(pl.source().id()));
        int reward = 0;
        List<Badge> unlockedBadges = List.of();
        Instant now = time.now();

        if (optimal && !alreadyOptimal) {
            reward = pl.source().rewardPoints();
            int updated = jdbc.update("""
                    INSERT INTO architecture_lab_completions (user_id, lab_id, track_id, selected_option, optimal, reward_points, completed_at)
                    VALUES (?, ?, ?, ?, true, ?, ?)
                    ON CONFLICT (user_id, lab_id) DO UPDATE
                        SET selected_option = EXCLUDED.selected_option, optimal = true,
                            reward_points = EXCLUDED.reward_points, completed_at = EXCLUDED.completed_at
                        WHERE NOT architecture_lab_completions.optimal
                    """, userId, pl.source().id(), pl.track().id(), optionIndex, reward, Timestamp.from(now));
            if (updated == 1) {
                wallet.credit(user, reward, TxType.ARCH_LAB_REWARD, "Laborator de arhitectură: " + pl.source().title());
                quests.track(user, Action.SOLVE_QUIZ, 1);
                unlockedBadges = badges.evaluate(user, Badge.SYSTEM_ARCHITECT);
            } else {
                reward = 0;
                alreadyOptimal = true;
            }
        } else if (!optimal && !alreadyOptimal) {
            jdbc.update("""
                    INSERT INTO architecture_lab_completions (user_id, lab_id, track_id, selected_option, optimal, reward_points, completed_at)
                    VALUES (?, ?, ?, ?, false, 0, ?)
                    ON CONFLICT (user_id, lab_id) DO UPDATE
                        SET selected_option = EXCLUDED.selected_option, completed_at = EXCLUDED.completed_at
                        WHERE NOT architecture_lab_completions.optimal
                    """, userId, pl.source().id(), pl.track().id(), optionIndex, Timestamp.from(now));
        }

        List<Map<String, Object>> analysis = new ArrayList<>(pl.options().size());
        for (int i = 0; i < pl.options().size(); i++) {
            ArchLabOption opt = pl.options().get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("index", i);
            item.put("label", opt.label());
            item.put("tradeoff", opt.tradeoff());
            item.put("optimal", i == pl.optimalIndex());
            analysis.add(item);
        }

        String msg = optimal
                ? (reward > 0 ? "Arhitectură optimă aleasă! Ai câștigat +" + reward + " AP. 🏛️"
                : "Arhitectură optimă! Recompensa acestui scenariu a fost deja revendicată.")
                : "Această variantă introduce riscuri în producție. Analizează compromisurile de mai jos și încearcă din nou!";

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("optimal", optimal);
        res.put("alreadyCompleted", alreadyOptimal);
        res.put("selectedIndex", optionIndex);
        res.put("optimalIndex", pl.optimalIndex());
        res.put("rewardPoints", reward);
        res.put("options", analysis);
        res.put("message", msg);
        res.put("newBalance", user.getActivityPoints());
        res.put("badgesUnlocked", unlockedBadges.stream().map(Badge::name).toList());
        return res;
    }

    private Map<String, Boolean> loadLabOptimalById(String userId) {
        Map<String, Boolean> map = new HashMap<>();
        jdbc.query("SELECT lab_id, optimal FROM architecture_lab_completions WHERE user_id = ?", rs -> {
            map.put(rs.getString("lab_id"), rs.getBoolean("optimal"));
        }, userId);
        return map;
    }

    private static String certCode(String userId, String trackId, int level, boolean labDone) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(("GT-CERT|" + userId + "|" + trackId + "|L" + level + "|" + labDone)
                    .getBytes(StandardCharsets.UTF_8));
            return "GT-" + HexFormat.of().formatHex(digest).substring(0, 10).toUpperCase(Locale.ROOT);
        } catch (Exception e) {
            return "GT-CERT";
        }
    }
}
