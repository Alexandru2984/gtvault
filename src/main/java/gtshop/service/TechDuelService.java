package gtshop.service;

import gtshop.game.Badge;
import gtshop.game.Economy;
import gtshop.game.SkillBank;
import gtshop.game.SkillBank.PreparedQuestion;
import gtshop.game.SkillBank.SkillTrack;
import gtshop.model.TxType;
import gtshop.model.UserProfile;
import gtshop.repository.UserRepository;
import gtshop.util.Ids;
import gtshop.web.ApiException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Dueluri Tehnice Asincrone 1v1 (Tech Duel).
 * Fara miza in AP: ambii participanti primesc acelasi set de 5 intrebari cronometrate pe server,
 * iar bonusurile zilnice sunt plafonate pentru a impiedica farming-ul intre conturi.
 */
@Service
public class TechDuelService {
    public static final int QUESTIONS_PER_DUEL = 5;
    static final String DAILY_DUELS_COUNTER = "TECH_DUELS_REWARDED";
    private static final Set<String> TRACKS = Set.of("MIXED", "JAVA_BACKEND", "WEB_FRONTEND", "PYTHON_DATA", "DEVOPS_CLOUD");

    private final SkillBank bank;
    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final WalletService wallet;
    private final DailyCounterService counters;
    private final BadgeService badges;
    private final NotificationService notifications;
    private final ObjectMapper json;
    private final TimeService time;

    public TechDuelService(SkillBank bank, JdbcTemplate jdbc, UserRepository users, WalletService wallet,
                           DailyCounterService counters, BadgeService badges, NotificationService notifications,
                           ObjectMapper json, TimeService time) {
        this.bank = bank;
        this.jdbc = jdbc;
        this.users = users;
        this.wallet = wallet;
        this.counters = counters;
        this.badges = badges;
        this.notifications = notifications;
        this.json = json;
        this.time = time;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> lobby(Optional<String> viewerId) {
        Instant now = time.now();
        String uid = viewerId.orElse("");
        List<Map<String, Object>> openRows = jdbc.queryForList("""
                SELECT d.*,
                       c.name AS c_name, c.public_profile AS c_pub,
                       o.name AS o_name, o.public_profile AS o_pub,
                       t.name AS t_name, t.public_profile AS t_pub
                FROM tech_duels d
                JOIN users c ON c.id = d.challenger_id
                LEFT JOIN users o ON o.id = d.opponent_id
                LEFT JOIN users t ON t.id = d.target_opponent_id
                WHERE d.status = 'OPEN' AND d.expires_at > ? AND NOT c.banned
                  AND (d.target_opponent_id IS NULL OR d.target_opponent_id = ? OR d.challenger_id = ?)
                ORDER BY d.created_at DESC LIMIT 20
                """, Timestamp.from(now), uid, uid);

        List<Map<String, Object>> open = openRows.stream().map(r -> summaryView(r, viewerId)).toList();
        List<Map<String, Object>> mine = List.of();
        Map<String, Object> stats = null;

        if (viewerId.isPresent()) {
            String me = viewerId.get();
            List<Map<String, Object>> myRows = jdbc.queryForList("""
                    SELECT d.*,
                           c.name AS c_name, c.public_profile AS c_pub,
                           o.name AS o_name, o.public_profile AS o_pub,
                           t.name AS t_name, t.public_profile AS t_pub
                    FROM tech_duels d
                    JOIN users c ON c.id = d.challenger_id
                    LEFT JOIN users o ON o.id = d.opponent_id
                    LEFT JOIN users t ON t.id = d.target_opponent_id
                    WHERE d.challenger_id = ? OR d.opponent_id = ? OR (d.target_opponent_id = ? AND d.status = 'OPEN' AND d.expires_at > ?)
                    ORDER BY d.created_at DESC LIMIT 20
                    """, me, me, me, Timestamp.from(now));
            mine = myRows.stream().map(r -> summaryView(r, viewerId)).toList();
            stats = statsFor(me);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("openDuels", open);
        res.put("myDuels", mine);
        res.put("stats", stats);
        res.put("config", Map.of(
                "questionsPerDuel", QUESTIONS_PER_DUEL,
                "winReward", Economy.DUEL_WIN_REWARD,
                "drawReward", Economy.DUEL_DRAW_REWARD,
                "participationReward", Economy.DUEL_PARTICIPATION_REWARD,
                "dailyRewardLimit", Economy.DUEL_REWARDS_PER_DAY));
        return res;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> publicSummary(String userId) {
        Integer played = jdbc.queryForObject(
                "SELECT count(*) FROM tech_duels WHERE status = 'COMPLETED' AND (challenger_id = ? OR opponent_id = ?)",
                Integer.class, userId, userId);
        Integer wins = jdbc.queryForObject(
                "SELECT count(*) FROM tech_duels WHERE status = 'COMPLETED' AND winner_id = ?",
                Integer.class, userId);
        return Map.of("played", played == null ? 0 : played, "wins", wins == null ? 0 : wins);
    }

    private Map<String, Object> statsFor(String userId) {
        Map<String, Object> pub = publicSummary(userId);
        Integer draws = jdbc.queryForObject("""
                SELECT count(*) FROM tech_duels
                WHERE status = 'COMPLETED' AND winner_id IS NULL AND (challenger_id = ? OR opponent_id = ?)
                """, Integer.class, userId, userId);
        int used = counters.get(userId, DAILY_DUELS_COUNTER);
        Map<String, Object> s = new LinkedHashMap<>(pub);
        s.put("draws", draws == null ? 0 : draws);
        s.put("dailyRewardLimit", Economy.DUEL_REWARDS_PER_DAY);
        s.put("dailyRewardsLeft", Math.max(0, Economy.DUEL_REWARDS_PER_DAY - used));
        return s;
    }

    @Transactional
    public Map<String, Object> startDuel(String userId, String trackInput, String targetOpponentInput) {
        UserProfile user = wallet.lock(userId);
        WalletService.requireVerified(user);
        String trackId = trackInput == null || trackInput.isBlank()
                ? "MIXED" : trackInput.trim().toUpperCase(Locale.ROOT);
        if (!TRACKS.contains(trackId)) {
            throw ApiException.badRequest("Alege o specializare validă pentru duel.");
        }

        String targetId = null;
        if (targetOpponentInput != null && !targetOpponentInput.isBlank()) {
            String candidate = targetOpponentInput.trim();
            if (candidate.equals(userId)) {
                throw ApiException.badRequest("Nu te poți provoca singur la duel.");
            }
            UserProfile target = users.findById(candidate)
                    .filter(u -> !u.isBanned() && u.isPublicProfile())
                    .orElseThrow(() -> ApiException.notFound("Membrul provocat nu a fost găsit sau are profilul privat."));
            if (!target.isEmailVerified()) {
                throw new ApiException(HttpStatus.CONFLICT, "OPPONENT_UNVERIFIED",
                        "Membrul provocat nu și-a confirmat încă adresa de email.");
            }
            targetId = target.getId();
        }

        Instant now = time.now();
        Integer activePlaying = jdbc.queryForObject(
                "SELECT count(*) FROM tech_duels WHERE challenger_id = ? AND status = 'CHALLENGER_PLAYING'",
                Integer.class, userId);
        if (activePlaying != null && activePlaying >= 3) {
            throw new ApiException(HttpStatus.CONFLICT, "DUEL_IN_PROGRESS",
                    "Ai deja dueluri începute și netrimise. Finalizează-le din lista ta înainte de a porni altul.");
        }
        Integer openCount = jdbc.queryForObject(
                "SELECT count(*) FROM tech_duels WHERE challenger_id = ? AND status = 'OPEN' AND expires_at > ?",
                Integer.class, userId, Timestamp.from(now));
        if (openCount != null && openCount >= 5) {
            throw new ApiException(HttpStatus.CONFLICT, "TOO_MANY_OPEN_DUELS",
                    "Ai deja 5 provocări deschise în arenă. Așteaptă ca un coleg să le accepte!");
        }

        String duelId = "duel-" + Ids.code(12).toLowerCase(Locale.ROOT);
        List<String> qIds = bank.pickDuelQuestionIds(trackId, QUESTIONS_PER_DUEL, duelId);
        if (qIds.size() < QUESTIONS_PER_DUEL) {
            throw new IllegalStateException("Banca de întrebări nu are suficiente întrebări pentru duel.");
        }
        String qJson;
        try {
            qJson = json.writeValueAsString(qIds);
        } catch (JacksonException e) {
            throw new IllegalStateException("Nu am putut serializa întrebările duelului.", e);
        }

        jdbc.update("""
                INSERT INTO tech_duels (id, challenger_id, target_opponent_id, track_id, question_ids,
                    challenger_started_at, status, created_at, expires_at)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, 'CHALLENGER_PLAYING', ?, ?)
                """, duelId, userId, targetId, trackId, qJson,
                Timestamp.from(now), Timestamp.from(now), Timestamp.from(now.plus(Duration.ofHours(48))));

        return detail(duelId, Optional.of(userId));
    }

    @Transactional
    public Map<String, Object> acceptDuel(String userId, String duelId) {
        UserProfile opponent = wallet.lock(userId);
        WalletService.requireVerified(opponent);
        var rows = jdbc.queryForList("SELECT * FROM tech_duels WHERE id = ? FOR UPDATE", duelId);
        if (rows.isEmpty()) {
            throw ApiException.notFound("Duelul nu a fost găsit.");
        }
        Map<String, Object> row = rows.getFirst();
        String status = (String) row.get("status");
        String challengerId = (String) row.get("challenger_id");
        String targetOpponent = (String) row.get("target_opponent_id");
        Instant expiresAt = ((Timestamp) row.get("expires_at")).toInstant();

        if (userId.equals(challengerId)) {
            throw ApiException.badRequest("Nu poți accepta propria provocare.");
        }
        if ("OPPONENT_PLAYING".equals(status) && userId.equals(row.get("opponent_id"))) {
            return detail(duelId, Optional.of(userId));
        }
        if (!"OPEN".equals(status) || !expiresAt.isAfter(time.now())) {
            throw new ApiException(HttpStatus.CONFLICT, "DUEL_UNAVAILABLE",
                    "Această provocare a fost deja preluată sau a expirat.");
        }
        if (targetOpponent != null && !targetOpponent.equals(userId)) {
            throw ApiException.forbidden("Această provocare este adresată unui alt membru.");
        }

        jdbc.update("""
                UPDATE tech_duels SET opponent_id = ?, opponent_started_at = ?, status = 'OPPONENT_PLAYING'
                WHERE id = ?
                """, userId, Timestamp.from(time.now()), duelId);
        return detail(duelId, Optional.of(userId));
    }

    @Transactional
    public Map<String, Object> submitDuel(String userId, String duelId, List<Integer> answers) {
        if (answers == null || answers.size() != QUESTIONS_PER_DUEL) {
            throw ApiException.badRequest("Răspunde la toate cele " + QUESTIONS_PER_DUEL + " întrebări ale duelului.");
        }
        var rows = jdbc.queryForList("SELECT * FROM tech_duels WHERE id = ? FOR UPDATE", duelId);
        if (rows.isEmpty()) {
            throw ApiException.notFound("Duelul nu a fost găsit.");
        }
        Map<String, Object> row = rows.getFirst();
        String status = (String) row.get("status");
        String challengerId = (String) row.get("challenger_id");
        String opponentId = (String) row.get("opponent_id");
        String targetOpponentId = (String) row.get("target_opponent_id");
        List<PreparedQuestion> questions = loadPreparedQuestions((String) row.get("question_ids").toString(), duelId);

        for (int i = 0; i < QUESTIONS_PER_DUEL; i++) {
            Integer pick = answers.get(i);
            if (pick == null || pick < 0 || pick >= questions.get(i).options().size()) {
                throw ApiException.badRequest("Varianta aleasă pentru întrebarea " + (i + 1) + " nu este validă.");
            }
        }

        Instant now = time.now();
        if ("CHALLENGER_PLAYING".equals(status) && userId.equals(challengerId)) {
            UserProfile challenger = wallet.lock(userId);
            WalletService.requireVerified(challenger);
            int score = scoreAnswers(questions, answers);
            Instant started = ((Timestamp) row.get("challenger_started_at")).toInstant();
            long elapsed = clampElapsed(Duration.between(started, now).toMillis());
            jdbc.update("""
                    UPDATE tech_duels
                    SET challenger_submitted_at = ?, challenger_score = ?, challenger_elapsed_ms = ?, status = 'OPEN'
                    WHERE id = ?
                    """, Timestamp.from(now), score, elapsed, duelId);
            if (targetOpponentId != null) {
                notifications.notify(targetOpponentId, "COMMUNITY",
                        "Provocare Tech Duel 1v1 ⚔️",
                        (challenger.isPublicProfile() ? challenger.getName() : "Un membru GT")
                                + " te-a provocat la un Tech Duel (" + trackLabel((String) row.get("track_id")) + ").",
                        "⚔️", "#/trasee#arena");
            }
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("success", true);
            res.put("phase", "OPEN");
            res.put("score", score);
            res.put("totalQuestions", QUESTIONS_PER_DUEL);
            res.put("elapsedMs", elapsed);
            res.put("rewardPoints", 0);
            res.put("newBalance", challenger.getActivityPoints());
            res.put("badgesUnlocked", List.of());
            res.put("message", "Scor înregistrat (" + score + "/" + QUESTIONS_PER_DUEL
                    + ")! Provocarea este acum deschisă în Arenă; bonusul se acordă când un adversar termină runda.");
            res.put("duel", detail(duelId, Optional.of(userId)));
            return res;
        }

        if ("OPPONENT_PLAYING".equals(status) && userId.equals(opponentId)) {
            // Blocam cele doua conturi in ordine lexicografica pentru a preveni orice deadlock.
            UserProfile challenger;
            UserProfile opponent;
            if (challengerId.compareTo(opponentId) < 0) {
                challenger = wallet.lockForAdmin(challengerId);
                opponent = wallet.lock(opponentId);
            } else {
                opponent = wallet.lock(opponentId);
                challenger = wallet.lockForAdmin(challengerId);
            }
            WalletService.requireVerified(opponent);

            int cScore = ((Number) row.get("challenger_score")).intValue();
            long cElapsed = ((Number) row.get("challenger_elapsed_ms")).longValue();
            int oScore = scoreAnswers(questions, answers);
            Instant oStarted = ((Timestamp) row.get("opponent_started_at")).toInstant();
            long oElapsed = clampElapsed(Duration.between(oStarted, now).toMillis());

            String winnerId = resolveWinner(challengerId, cScore, cElapsed, opponentId, oScore, oElapsed);
            int cReward = awardParticipant(challenger, challengerId.equals(winnerId), winnerId == null, cScore);
            List<Badge> oBadges = new ArrayList<>();
            int oReward = awardParticipantWithBadges(opponent, opponentId.equals(winnerId), winnerId == null, oScore, oBadges);

            jdbc.update("""
                    UPDATE tech_duels
                    SET opponent_submitted_at = ?, opponent_score = ?, opponent_elapsed_ms = ?,
                        status = 'COMPLETED', winner_id = ?, challenger_reward = ?, opponent_reward = ?, completed_at = ?
                    WHERE id = ?
                    """, Timestamp.from(now), oScore, oElapsed, winnerId, cReward, oReward, Timestamp.from(now), duelId);

            String outcomeForChallenger = challengerId.equals(winnerId) ? "Ai câștigat duelul"
                    : (winnerId == null ? "Duel încheiat la egalitate" : "Duel încheiat");
            notifications.notify(challengerId, "COMMUNITY",
                    outcomeForChallenger + " (" + cScore + "–" + oScore + ") ⚔️",
                    cReward > 0 ? "Ai primit +" + cReward + " AP din Tech Duel 1v1." : "Vezi rezultatul complet în Arena Tech Duel.",
                    "⚔️", "#/trasee#arena");

            String msg;
            if (opponentId.equals(winnerId)) {
                msg = "Victorie în Tech Duel (" + oScore + "–" + cScore + ")!"
                        + (oReward > 0 ? " Ai câștigat +" + oReward + " AP. ⚔️" : " (cota zilnică de bonusuri din dueluri a fost atinsă)");
            } else if (winnerId == null) {
                msg = "Egalitate strânsă (" + oScore + "–" + cScore + ")!"
                        + (oReward > 0 ? " +" + oReward + " AP." : "");
            } else {
                msg = "Scor final " + oScore + "–" + cScore + "."
                        + (oReward > 0 ? " +" + oReward + " AP pentru participare!" : " Revino pentru revanșă!");
            }

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("success", true);
            res.put("phase", "COMPLETED");
            res.put("score", oScore);
            res.put("opponentScore", cScore);
            res.put("totalQuestions", QUESTIONS_PER_DUEL);
            res.put("elapsedMs", oElapsed);
            res.put("winnerId", winnerId);
            res.put("won", opponentId.equals(winnerId));
            res.put("draw", winnerId == null);
            res.put("rewardPoints", oReward);
            res.put("newBalance", opponent.getActivityPoints());
            res.put("badgesUnlocked", oBadges.stream().map(Badge::name).toList());
            res.put("results", buildResults(questions, answers));
            res.put("message", msg);
            res.put("duel", detail(duelId, Optional.of(userId)));
            return res;
        }

        throw new ApiException(HttpStatus.CONFLICT, "DUEL_STATE_INVALID",
                "Acest duel nu așteaptă răspunsuri din partea ta în acest moment.");
    }

    @Transactional(readOnly = true)
    public Map<String, Object> detail(String duelId, Optional<String> viewerId) {
        var rows = jdbc.queryForList("""
                SELECT d.*,
                       c.name AS c_name, c.public_profile AS c_pub,
                       o.name AS o_name, o.public_profile AS o_pub,
                       t.name AS t_name, t.public_profile AS t_pub
                FROM tech_duels d
                JOIN users c ON c.id = d.challenger_id
                LEFT JOIN users o ON o.id = d.opponent_id
                LEFT JOIN users t ON t.id = d.target_opponent_id
                WHERE d.id = ?
                """, duelId);
        if (rows.isEmpty()) {
            throw ApiException.notFound("Duelul nu a fost găsit.");
        }
        Map<String, Object> row = rows.getFirst();
        Map<String, Object> out = summaryView(row, viewerId);
        String status = (String) row.get("status");
        String viewer = viewerId.orElse("");
        boolean isActiveChallenger = "CHALLENGER_PLAYING".equals(status) && viewer.equals(row.get("challenger_id"));
        boolean isActiveOpponent = "OPPONENT_PLAYING".equals(status) && viewer.equals(row.get("opponent_id"));
        boolean isCompletedParticipant = "COMPLETED".equals(status)
                && (viewer.equals(row.get("challenger_id")) || viewer.equals(row.get("opponent_id")));

        if (isActiveChallenger || isActiveOpponent || isCompletedParticipant) {
            List<PreparedQuestion> qs = loadPreparedQuestions(row.get("question_ids").toString(), duelId);
            List<Map<String, Object>> qViews = qs.stream().map(q -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", q.id());
                m.put("question", q.question());
                m.put("options", q.options());
                if ("COMPLETED".equals(status)) {
                    m.put("correctIndex", q.correctIndex());
                    m.put("explanation", q.explanation());
                }
                return m;
            }).toList();
            out.put("questions", qViews);
        }
        return out;
    }

    private int awardParticipant(UserProfile user, boolean won, boolean draw, int score) {
        return awardParticipantWithBadges(user, won, draw, score, new ArrayList<>());
    }

    private int awardParticipantWithBadges(UserProfile user, boolean won, boolean draw, int score, List<Badge> outBadges) {
        if (user.isBanned() || !user.isEmailVerified()) return 0;
        int prize = won ? Economy.DUEL_WIN_REWARD
                : (draw && score > 0 ? Economy.DUEL_DRAW_REWARD
                : (score > 0 ? Economy.DUEL_PARTICIPATION_REWARD : 0));
        if (prize <= 0) return 0;
        if (counters.get(user.getId(), DAILY_DUELS_COUNTER) >= Economy.DUEL_REWARDS_PER_DAY) {
            return 0;
        }
        counters.consume(user.getId(), DAILY_DUELS_COUNTER, 1, Economy.DUEL_REWARDS_PER_DAY, "");
        String label = won ? "Victorie Tech Duel 1v1" : (draw ? "Egalitate Tech Duel 1v1" : "Participare Tech Duel 1v1");
        wallet.credit(user, prize, TxType.TECH_DUEL_REWARD, label + " (" + score + "/" + QUESTIONS_PER_DUEL + ")");
        outBadges.addAll(badges.evaluate(user, Badge.DUEL_CONTENDER, Badge.ARENA_CHAMPION));
        return prize;
    }

    private static String resolveWinner(String cId, int cScore, long cMs, String oId, int oScore, long oMs) {
        if (cScore > oScore) return cId;
        if (oScore > cScore) return oId;
        if (cScore == 0) return null;
        if (Math.abs(cMs - oMs) < 1500L) return null;
        return cMs < oMs ? cId : oId;
    }

    private static int scoreAnswers(List<PreparedQuestion> qs, List<Integer> answers) {
        int s = 0;
        for (int i = 0; i < qs.size(); i++) {
            if (answers.get(i) == qs.get(i).correctIndex()) s++;
        }
        return s;
    }

    private static List<Map<String, Object>> buildResults(List<PreparedQuestion> qs, List<Integer> answers) {
        List<Map<String, Object>> out = new ArrayList<>(qs.size());
        for (int i = 0; i < qs.size(); i++) {
            PreparedQuestion q = qs.get(i);
            int picked = answers.get(i);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", q.id());
            r.put("pickedIndex", picked);
            r.put("correctIndex", q.correctIndex());
            r.put("correct", picked == q.correctIndex());
            r.put("explanation", q.explanation());
            out.add(r);
        }
        return out;
    }

    private List<PreparedQuestion> loadPreparedQuestions(String rawJson, String duelId) {
        try {
            List<String> ids = json.readValue(rawJson, new TypeReference<List<String>>() {});
            List<PreparedQuestion> out = new ArrayList<>(ids.size());
            for (String qId : ids) {
                PreparedQuestion pq = bank.prepareDuelQuestion(qId, duelId);
                if (pq == null) throw new IllegalStateException("Întrebarea " + qId + " lipsește din bancă.");
                out.add(pq);
            }
            return out;
        } catch (JacksonException e) {
            throw new IllegalStateException("Întrebările duelului nu pot fi citite.", e);
        }
    }

    private Map<String, Object> summaryView(Map<String, Object> r, Optional<String> viewerId) {
        String viewer = viewerId.orElse("");
        String cId = (String) r.get("challenger_id");
        String oId = (String) r.get("opponent_id");
        String tId = (String) r.get("target_opponent_id");
        boolean isChallenger = viewer.equals(cId);
        boolean isOpponent = viewer.equals(oId);
        boolean cPub = Boolean.TRUE.equals(r.get("c_pub"));
        boolean oPub = Boolean.TRUE.equals(r.get("o_pub"));
        String status = (String) r.get("status");
        String trackId = (String) r.get("track_id");

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("status", status);
        m.put("trackId", trackId);
        m.put("trackLabel", trackLabel(trackId));
        m.put("challengerName", isChallenger || cPub ? r.get("c_name") : "Un membru");
        m.put("challengerId", isChallenger || cPub ? cId : null);
        m.put("opponentName", oId == null ? null : (isOpponent || oPub ? r.get("o_name") : "Un membru"));
        m.put("opponentId", oId == null ? null : (isOpponent || oPub ? oId : null));
        m.put("targetedToMe", !viewer.isEmpty() && viewer.equals(tId));
        m.put("isChallenger", isChallenger);
        m.put("isOpponent", isOpponent);
        m.put("canAccept", !viewer.isEmpty() && !isChallenger && "OPEN".equals(status)
                && (tId == null || viewer.equals(tId)));
        m.put("canResume", (isChallenger && "CHALLENGER_PLAYING".equals(status))
                || (isOpponent && "OPPONENT_PLAYING".equals(status)));

        if ("COMPLETED".equals(status) || isChallenger) {
            m.put("challengerScore", r.get("challenger_score"));
            m.put("challengerElapsedMs", r.get("challenger_elapsed_ms"));
        }
        if ("COMPLETED".equals(status)) {
            m.put("opponentScore", r.get("opponent_score"));
            m.put("opponentElapsedMs", r.get("opponent_elapsed_ms"));
            String wId = (String) r.get("winner_id");
            m.put("draw", wId == null);
            m.put("won", !viewer.isEmpty() && viewer.equals(wId));
            m.put("winnerSide", wId == null ? "DRAW" : (wId.equals(cId) ? "CHALLENGER" : "OPPONENT"));
            if (isChallenger) m.put("myReward", r.get("challenger_reward"));
            else if (isOpponent) m.put("myReward", r.get("opponent_reward"));
            m.put("completedAt", r.get("completed_at") == null ? null : ((Timestamp) r.get("completed_at")).toInstant());
        }
        m.put("createdAt", ((Timestamp) r.get("created_at")).toInstant());
        m.put("expiresAt", ((Timestamp) r.get("expires_at")).toInstant());
        return m;
    }

    private String trackLabel(String trackId) {
        if ("MIXED".equals(trackId)) return "⚡ Mix Poliglot (toate traseele)";
        SkillTrack t = bank.track(trackId);
        return t == null ? trackId : (t.icon() + " " + t.title());
    }

    private static long clampElapsed(long ms) {
        return Math.max(1_000L, Math.min(300_000L, ms));
    }
}
