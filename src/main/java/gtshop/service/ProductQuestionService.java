package gtshop.service;

import gtshop.game.Tiers;
import gtshop.model.UserProfile;
import gtshop.util.AvatarCatalog;
import gtshop.util.Ids;
import gtshop.util.InputSanitizer;
import gtshop.web.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Intrebari si raspunsuri pe paginile de produs. Raspunsurile cumparatorilor care au primit produsul
 * sunt marcate ca verificate, iar cele ale administratorilor confirmati cu 2FA ca oficiale.
 * Nu se acorda AP pentru intrebari sau raspunsuri, deci nu exista stimulent pentru mesaje de umplutura.
 */
@Service
public class ProductQuestionService {
    public static final int QUESTION_MIN = 10;
    public static final int QUESTION_MAX = 300;
    public static final int ANSWER_MIN = 2;
    public static final int ANSWER_MAX = 600;
    public static final int DAILY_QUESTIONS = 5;
    public static final int DAILY_ANSWERS = 20;
    private static final int MAX_PAGE_SIZE = 20;
    private static final int MAX_ANSWERS_PER_QUESTION = 20;
    static final String QUESTIONS_KEY = "QA_QUESTIONS";
    static final String ANSWERS_KEY = "QA_ANSWERS";

    private final JdbcTemplate jdbc;
    private final WalletService wallet;
    private final DailyCounterService counters;
    private final NotificationService notifications;
    private final TimeService time;

    public ProductQuestionService(JdbcTemplate jdbc, WalletService wallet, DailyCounterService counters,
                                  NotificationService notifications, TimeService time) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.counters = counters;
        this.notifications = notifications;
        this.time = time;
    }

    public record Author(String id, String name, String avatar, String tierIcon) {}

    public record AnswerView(String id, String body, Instant createdAt, boolean official, boolean verified,
                             int helpfulCount, boolean votedHelpful, boolean mine, Author author) {}

    public record QuestionView(String id, String body, Instant createdAt, boolean mine, Author author,
                               int answerCount, List<AnswerView> answers) {}

    // ------------------------------------------------------------------ citire

    @Transactional(readOnly = true)
    public Map<String, Object> list(String rewardId, int page, int size, Optional<String> viewer) {
        requireReward(rewardId, false);
        int p = Math.max(0, page);
        int s = Math.min(MAX_PAGE_SIZE, Math.max(1, size));
        String me = viewer.orElse("");
        // Aceleasi filtre ca lista (fara ascunse si fara conturi suspendate), ca paginarea sa fie exacta.
        Integer total = jdbc.queryForObject("""
                SELECT count(*) FROM product_questions q JOIN users u ON u.id = q.user_id
                WHERE q.reward_id = ? AND NOT q.hidden AND NOT u.banned""", Integer.class, rewardId);
        // Intrebarile cu raspunsuri si cele mai recente primele; offset pe long pentru pagini mari.
        List<QuestionView> questions = jdbc.query("""
                SELECT * FROM (
                  SELECT q.id, q.body, q.created_at, q.user_id, u.name, u.avatar, u.public_profile, u.total_points_earned,
                         (SELECT count(*) FROM product_answers a JOIN users au ON au.id = a.user_id
                          WHERE a.question_id = q.id AND NOT a.hidden AND NOT au.banned) AS answers
                  FROM product_questions q JOIN users u ON u.id = q.user_id
                  WHERE q.reward_id = ? AND NOT q.hidden AND NOT u.banned
                ) listed
                ORDER BY answers > 0 DESC, created_at DESC, id
                LIMIT ? OFFSET ?
                """, (rs, i) -> new QuestionView(rs.getString("id"), rs.getString("body"),
                rs.getTimestamp("created_at").toInstant(), rs.getString("user_id").equals(me),
                author(rs, me), rs.getInt("answers"), new ArrayList<>()), rewardId, s, (long) p * s);
        if (!questions.isEmpty()) {
            Map<String, QuestionView> byId = new LinkedHashMap<>();
            questions.forEach(q -> byId.put(q.id(), q));
            String in = String.join(",", Collections.nCopies(byId.size(), "?"));
            // Parametrii in ordinea din SQL: votul propriu, produsul pentru „verificat”, id-urile, limita.
            List<Object> args = new ArrayList<>(List.of(me, rewardId));
            args.addAll(byId.keySet());
            args.add(MAX_ANSWERS_PER_QUESTION);
            jdbc.query("""
                    SELECT * FROM (
                      SELECT a.id, a.question_id, a.body, a.created_at, a.official, a.helpful_count, a.user_id,
                             u.name, u.avatar, u.public_profile, u.total_points_earned,
                             EXISTS (SELECT 1 FROM product_answer_votes v WHERE v.answer_id = a.id AND v.user_id = ?) AS voted,
                             %s AS verified,
                             row_number() OVER (PARTITION BY a.question_id
                                ORDER BY a.official DESC, a.helpful_count DESC, a.created_at, a.id) AS pos
                      FROM product_answers a JOIN users u ON u.id = a.user_id
                      WHERE NOT a.hidden AND NOT u.banned AND a.question_id IN (%s)
                    ) ranked WHERE pos <= ? ORDER BY question_id, pos
                    """.formatted(ReviewService.RECEIVED.formatted("a.user_id", "?"), in),
                    rs -> {
                        byId.get(rs.getString("question_id")).answers().add(new AnswerView(rs.getString("id"),
                                rs.getString("body"), rs.getTimestamp("created_at").toInstant(), rs.getBoolean("official"),
                                rs.getBoolean("verified"), rs.getInt("helpful_count"), rs.getBoolean("voted"),
                                rs.getString("user_id").equals(me), author(rs, me)));
                    }, args.toArray());
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("items", questions);
        res.put("page", p);
        res.put("size", s);
        res.put("total", total == null ? 0 : total);
        res.put("limits", Map.of("questionMin", QUESTION_MIN, "questionMax", QUESTION_MAX,
                "answerMin", ANSWER_MIN, "answerMax", ANSWER_MAX));
        return res;
    }

    // ------------------------------------------------------------------ scriere

    @Transactional
    public QuestionView ask(String userId, String rewardId, String rawBody) {
        String body = InputSanitizer.cleanText(rawBody, QUESTION_MIN, QUESTION_MAX, "Întrebarea");
        wallet.lock(userId);
        requireReward(rewardId, true);
        Integer duplicate = jdbc.queryForObject("""
                SELECT count(*) FROM product_questions WHERE reward_id = ? AND user_id = ? AND lower(body) = lower(?)
                """, Integer.class, rewardId, userId, body);
        if (duplicate != null && duplicate > 0) {
            throw ApiException.conflict("DUPLICATE_QUESTION", "Ai pus deja această întrebare pentru produs.");
        }
        counters.consume(userId, QUESTIONS_KEY, 1, DAILY_QUESTIONS,
                "Poți pune cel mult " + DAILY_QUESTIONS + " întrebări pe zi.");
        String id = Ids.prefixed("q-");
        jdbc.update("INSERT INTO product_questions (id, reward_id, user_id, body, created_at) VALUES (?, ?, ?, ?, ?)",
                id, rewardId, userId, body, Timestamp.from(time.now()));
        return question(id, userId);
    }

    @Transactional
    public AnswerView answer(String userId, boolean adminSession, String questionId, String rawBody) {
        String body = InputSanitizer.cleanText(rawBody, ANSWER_MIN, ANSWER_MAX, "Răspunsul");
        // Oficial doar daca sesiunea are drept de administrare (inclusiv 2FA) si rolul din baza este inca ADMIN.
        UserProfile me = wallet.lock(userId);
        boolean official = adminSession && me.isAdmin();
        Map<String, Object> q = jdbc.queryForList("""
                SELECT q.user_id, q.reward_id, w.name AS reward_name FROM product_questions q
                JOIN rewards w ON w.id = q.reward_id WHERE q.id = ? AND NOT q.hidden FOR SHARE OF q
                """, questionId).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Întrebarea nu a fost găsită."));
        String asker = (String) q.get("user_id");
        if (asker.equals(userId) && !official) {
            throw ApiException.badRequest("OWN_QUESTION", "Nu poți răspunde la propria întrebare. Așteaptă răspunsul comunității.");
        }
        counters.consume(userId, ANSWERS_KEY, 1, DAILY_ANSWERS, "Poți publica cel mult " + DAILY_ANSWERS + " răspunsuri pe zi.");
        String id = Ids.prefixed("ans-");
        int inserted = jdbc.update("""
                INSERT INTO product_answers (id, question_id, user_id, body, official, created_at)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (question_id, user_id) DO NOTHING
                """, id, questionId, userId, body, official, Timestamp.from(time.now()));
        if (inserted == 0) {
            throw ApiException.conflict("ALREADY_ANSWERED", "Ai răspuns deja la această întrebare.");
        }
        if (!asker.equals(userId)) {
            notifications.notify(asker, "QA", official ? "Echipa RewardHub ți-a răspuns 💬" : "Ai primit un răspuns 💬",
                    "La întrebarea ta despre „" + q.get("reward_name") + "”.", "💬", "#/produs/" + q.get("reward_id") + "#intrebari");
        }
        return answerView(id, userId, (String) q.get("reward_id"));
    }

    @Transactional
    public Map<String, Object> deleteQuestion(String userId, String questionId) {
        int removed = jdbc.update("DELETE FROM product_questions WHERE id = ? AND user_id = ?", questionId, userId);
        if (removed == 0) {
            throw ApiException.notFound("Întrebarea nu a fost găsită.");
        }
        return Map.of("success", true, "message", "Întrebarea și răspunsurile ei au fost șterse.");
    }

    @Transactional
    public Map<String, Object> deleteAnswer(String userId, String answerId) {
        int removed = jdbc.update("DELETE FROM product_answers WHERE id = ? AND user_id = ?", answerId, userId);
        if (removed == 0) {
            throw ApiException.notFound("Răspunsul nu a fost găsit.");
        }
        return Map.of("success", true, "message", "Răspunsul a fost șters.");
    }

    /** Comuta votul „util”; contorul se actualizeaza atomic, ca la recenzii. */
    @Transactional
    public Map<String, Object> toggleHelpful(String userId, String answerId) {
        List<String> author = jdbc.queryForList("""
                SELECT a.user_id FROM product_answers a JOIN product_questions q ON q.id = a.question_id
                WHERE a.id = ? AND NOT a.hidden AND NOT q.hidden""", String.class, answerId);
        if (author.isEmpty()) {
            throw ApiException.notFound("Răspunsul nu a fost găsit.");
        }
        if (author.get(0).equals(userId)) {
            throw ApiException.badRequest("OWN_ANSWER", "Nu îți poți vota propriul răspuns.");
        }
        boolean helpful;
        Integer count;
        if (jdbc.update("INSERT INTO product_answer_votes (answer_id, user_id, created_at) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
                answerId, userId, Timestamp.from(time.now())) == 1) {
            helpful = true;
            count = jdbc.queryForObject("UPDATE product_answers SET helpful_count = helpful_count + 1 WHERE id = ? RETURNING helpful_count",
                    Integer.class, answerId);
        } else {
            helpful = false;
            if (jdbc.update("DELETE FROM product_answer_votes WHERE answer_id = ? AND user_id = ?", answerId, userId) == 1) {
                count = jdbc.queryForObject("UPDATE product_answers SET helpful_count = greatest(helpful_count - 1, 0) WHERE id = ? RETURNING helpful_count",
                        Integer.class, answerId);
            } else {
                count = jdbc.queryForObject("SELECT helpful_count FROM product_answers WHERE id = ?", Integer.class, answerId);
            }
        }
        return Map.of("success", true, "helpful", helpful, "helpfulCount", count == null ? 0 : count);
    }

    @Transactional
    public Map<String, Object> report(String userId, boolean question, String targetId, String reason) {
        String r = reason == null ? "" : reason.trim().toUpperCase(Locale.ROOT);
        if (!ReviewService.REPORT_REASONS.contains(r)) {
            throw ApiException.badRequest("Motiv invalid. Valori permise: " + String.join(", ", ReviewService.REPORT_REASONS) + ".");
        }
        List<String> author = jdbc.queryForList(question
                ? "SELECT user_id FROM product_questions WHERE id = ? AND NOT hidden"
                : "SELECT user_id FROM product_answers WHERE id = ? AND NOT hidden", String.class, targetId);
        if (author.isEmpty()) {
            throw ApiException.notFound(question ? "Întrebarea nu a fost găsită." : "Răspunsul nu a fost găsit.");
        }
        if (author.get(0).equals(userId)) {
            throw ApiException.badRequest("OWN_CONTENT", "Nu îți poți raporta propriul mesaj.");
        }
        jdbc.update(question
                        ? "INSERT INTO product_qa_reports (question_id, user_id, reason, created_at) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING"
                        : "INSERT INTO product_qa_reports (answer_id, user_id, reason, created_at) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                targetId, userId, r, Timestamp.from(time.now()));
        return Map.of("success", true, "message", "Mulțumim! Un moderator va verifica mesajul.");
    }

    // ------------------------------------------------------------------ utilitare

    private void requireReward(String rewardId, boolean mustBeActive) {
        List<Boolean> active = jdbc.queryForList("SELECT active FROM rewards WHERE id = ?", Boolean.class, rewardId);
        if (active.isEmpty() || (mustBeActive && !Boolean.TRUE.equals(active.get(0)))) {
            throw ApiException.notFound("Produsul nu a fost găsit.");
        }
    }

    private QuestionView question(String id, String viewer) {
        return jdbc.query("""
                SELECT q.id, q.body, q.created_at, q.user_id, u.name, u.avatar, u.public_profile, u.total_points_earned
                FROM product_questions q JOIN users u ON u.id = q.user_id WHERE q.id = ?
                """, (rs, i) -> new QuestionView(rs.getString("id"), rs.getString("body"),
                rs.getTimestamp("created_at").toInstant(), true, author(rs, viewer), 0, List.of()), id).get(0);
    }

    private AnswerView answerView(String id, String viewer, String rewardId) {
        return jdbc.query("""
                SELECT a.id, a.body, a.created_at, a.official, a.helpful_count, a.user_id,
                       u.name, u.avatar, u.public_profile, u.total_points_earned, %s AS verified
                FROM product_answers a JOIN users u ON u.id = a.user_id WHERE a.id = ?
                """.formatted(ReviewService.RECEIVED.formatted("a.user_id", "?")),
                (rs, i) -> new AnswerView(rs.getString("id"), rs.getString("body"), rs.getTimestamp("created_at").toInstant(),
                        rs.getBoolean("official"), rs.getBoolean("verified"), rs.getInt("helpful_count"), false, true,
                        author(rs, viewer)), rewardId, id).get(0);
    }

    private static Author author(ResultSet rs, String viewer) throws SQLException {
        String id = rs.getString("user_id");
        boolean visible = rs.getBoolean("public_profile") || id.equals(viewer);
        return new Author(visible ? id : null, rs.getString("name"), AvatarCatalog.safe(rs.getString("avatar")),
                Tiers.forXp(rs.getInt("total_points_earned")).icon());
    }
}
