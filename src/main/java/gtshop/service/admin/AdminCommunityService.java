package gtshop.service.admin;

import gtshop.game.Tiers;
import gtshop.model.RewardProposal;
import gtshop.repository.RewardProposalRepository;
import gtshop.service.GuildService;
import gtshop.service.NotificationService;
import gtshop.service.ProposalService;
import gtshop.service.TimeService;
import gtshop.util.Ids;
import gtshop.util.InputSanitizer;
import gtshop.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Moderarea comunitatii: propuneri, recenzii si intrebari raportate, anunturi catre toti membrii. */
@Service
public class AdminCommunityService {
    private final RewardProposalRepository proposals;
    private final NotificationService notifications;
    private final AdminAudit audit;
    private final JdbcTemplate jdbc;
    private final TimeService time;

    public AdminCommunityService(RewardProposalRepository proposals, NotificationService notifications, AdminAudit audit,
                                 JdbcTemplate jdbc, TimeService time) {
        this.proposals = proposals;
        this.notifications = notifications;
        this.audit = audit;
        this.jdbc = jdbc;
        this.time = time;
    }

    // ------------------------------------------------------------------ propuneri

    @Transactional(readOnly = true)
    public List<Map<String, Object>> proposals(String status) {
        String st = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (st != null && !ProposalService.STATUSES.contains(st)) {
            throw ApiException.badRequest("Status invalid.");
        }
        return jdbc.queryForList("""
                SELECT p.id, p.title, p.category, p.description, p.status, p.votes_count, p.admin_note, p.created_at,
                       p.reviewed_at, u.id AS user_id, u.name AS user_name
                FROM reward_proposals p JOIN users u ON u.id = p.user_id
                WHERE (CAST(? AS varchar) IS NULL OR p.status = ?)
                ORDER BY CASE p.status WHEN 'PENDING' THEN 0 ELSE 1 END, p.votes_count DESC, p.created_at DESC
                LIMIT 300""", st, st);
    }

    @Transactional
    public Map<String, Object> setProposalStatus(String id, String status, String note) {
        String st = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!ProposalService.STATUSES.contains(st)) {
            throw ApiException.badRequest("Status invalid. Valori permise: " + String.join(", ", ProposalService.STATUSES) + ".");
        }
        String adminNote = InputSanitizer.cleanOptional(note, 255, "Nota");
        RewardProposal p = proposals.findByIdForUpdate(id)
                .orElseThrow(() -> ApiException.notFound("Propunerea nu a fost găsită."));
        String previous = p.getStatus();
        p.setStatus(st);
        p.setAdminNote(adminNote);
        p.setReviewedAt(time.now());
        proposals.save(p);
        if (!st.equals(previous) && p.getUser() != null) {
            String title = switch (st) {
                case "APPROVED" -> "Propunerea ta a fost aprobată 🎉";
                case "IMPLEMENTED" -> "Propunerea ta a devenit realitate 🚀";
                case "REJECTED" -> "Propunerea ta nu a fost aprobată";
                default -> "Propunerea ta este din nou în analiză";
            };
            notifications.notify(p.getUser().getId(), "MODERATION", title,
                    "„" + p.getTitle() + "”" + (adminNote != null ? " – " + adminNote : ""), "💡", "#/comunitate");
        }
        audit.record("PROPOSAL_STATUS", "PROPOSAL", p.getId(), previous + " -> " + st + (adminNote != null ? ": " + adminNote : ""));
        return Map.of("success", true, "id", p.getId(), "status", st, "message", "Statusul propunerii a fost actualizat.");
    }

    // ------------------------------------------------------------------ recenzii raportate

    @Transactional(readOnly = true)
    public List<Map<String, Object>> reportedReviews(boolean includeHidden) {
        return jdbc.queryForList("""
                SELECT r.id, r.reward_id, w.name AS reward_name, r.rating, r.comment, r.hidden, r.created_at,
                       u.id AS user_id, u.name AS user_name,
                       count(rep.user_id) AS reports, string_agg(DISTINCT rep.reason, ',') AS reasons,
                       max(rep.created_at) AS last_report_at
                FROM product_reviews r
                JOIN review_reports rep ON rep.review_id = r.id
                JOIN rewards w ON w.id = r.reward_id
                JOIN users u ON u.id = r.user_id
                WHERE ? OR NOT r.hidden
                GROUP BY r.id, w.name, u.id, u.name
                ORDER BY count(rep.user_id) DESC, max(rep.created_at) DESC
                LIMIT 200""", includeHidden);
    }

    @Transactional
    public Map<String, Object> moderateReview(String reviewId, boolean hide, String reason) {
        String why = InputSanitizer.cleanOptional(reason, 200, "Motivul");
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.user_id, r.hidden, w.name AS reward_name, r.reward_id FROM product_reviews r
                JOIN rewards w ON w.id = r.reward_id WHERE r.id = ? FOR UPDATE OF r""", reviewId);
        if (rows.isEmpty()) {
            throw ApiException.notFound("Recenzia nu a fost găsită.");
        }
        Map<String, Object> row = rows.get(0);
        boolean wasHidden = (Boolean) row.get("hidden");
        jdbc.update("UPDATE product_reviews SET hidden = ? WHERE id = ?", hide, reviewId);
        int dismissed = 0;
        if (!hide) {
            // Recenzia a fost verificata si e in regula: rapoartele existente se inchid
            dismissed = jdbc.update("DELETE FROM review_reports WHERE review_id = ?", reviewId);
        }
        if (hide && !wasHidden) {
            notifications.notify((String) row.get("user_id"), "MODERATION", "Recenzia ta a fost ascunsă de un moderator",
                    "Recenzia pentru „" + row.get("reward_name") + "” nu respectă regulile comunității"
                            + (why != null ? ": " + why : "."), "🛡️", "#/produs/" + row.get("reward_id"));
        }
        audit.record(hide ? "REVIEW_HIDE" : "REVIEW_APPROVE", "REVIEW", reviewId,
                (why != null ? why : "") + (dismissed > 0 ? " (" + dismissed + " rapoarte închise)" : ""));
        return Map.of("success", true, "hidden", hide, "reportsDismissed", dismissed,
                "message", hide ? "Recenzia a fost ascunsă." : "Recenzia este vizibilă, iar rapoartele au fost închise.");
    }

    // ------------------------------------------------------------------ intrebari si raspunsuri

    @Transactional(readOnly = true)
    public List<Map<String, Object>> reportedQa(boolean includeHidden) {
        return jdbc.queryForList("""
                SELECT t.kind, t.id, t.body, t.hidden, t.created_at, t.question, t.reward_id, w.name AS reward_name,
                       u.id AS user_id, u.name AS user_name,
                       count(rep.user_id) AS reports, string_agg(DISTINCT rep.reason, ',') AS reasons,
                       max(rep.created_at) AS last_report_at
                FROM (
                    SELECT 'question' AS kind, q.id, q.body, q.hidden, q.created_at, NULL AS question, q.reward_id, q.user_id
                    FROM product_questions q
                    UNION ALL
                    SELECT 'answer', a.id, a.body, a.hidden, a.created_at, q.body, q.reward_id, a.user_id
                    FROM product_answers a JOIN product_questions q ON q.id = a.question_id
                ) t
                JOIN product_qa_reports rep ON rep.question_id = t.id OR rep.answer_id = t.id
                JOIN rewards w ON w.id = t.reward_id
                JOIN users u ON u.id = t.user_id
                WHERE ? OR NOT t.hidden
                GROUP BY t.kind, t.id, t.body, t.hidden, t.created_at, t.question, t.reward_id, w.name, u.id, u.name
                ORDER BY count(rep.user_id) DESC, max(rep.created_at) DESC
                LIMIT 200""", includeHidden);
    }

    /** Intrebarile vizibile fara niciun raspuns vizibil, cele mai vechi primele: echipa le poate raspunde oficial. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> unansweredQuestions() {
        return jdbc.queryForList("""
                SELECT q.id, q.body, q.created_at, q.reward_id, w.name AS reward_name, u.id AS user_id, u.name AS user_name
                FROM product_questions q
                JOIN rewards w ON w.id = q.reward_id
                JOIN users u ON u.id = q.user_id
                WHERE NOT q.hidden AND NOT u.banned
                  AND NOT EXISTS (SELECT 1 FROM product_answers a WHERE a.question_id = q.id AND NOT a.hidden)
                ORDER BY q.created_at, q.id
                LIMIT 100""");
    }

    @Transactional
    public Map<String, Object> moderateQa(boolean question, String id, boolean hide, String reason) {
        String why = InputSanitizer.cleanOptional(reason, 200, "Motivul");
        List<Map<String, Object>> rows = jdbc.queryForList(question
                ? """
                  SELECT q.user_id, q.hidden, q.reward_id, w.name AS reward_name FROM product_questions q
                  JOIN rewards w ON w.id = q.reward_id WHERE q.id = ? FOR UPDATE OF q"""
                : """
                  SELECT a.user_id, a.hidden, q.reward_id, w.name AS reward_name FROM product_answers a
                  JOIN product_questions q ON q.id = a.question_id
                  JOIN rewards w ON w.id = q.reward_id WHERE a.id = ? FOR UPDATE OF a""", id);
        if (rows.isEmpty()) {
            throw ApiException.notFound(question ? "Întrebarea nu a fost găsită." : "Răspunsul nu a fost găsit.");
        }
        Map<String, Object> row = rows.get(0);
        boolean wasHidden = (Boolean) row.get("hidden");
        jdbc.update(question ? "UPDATE product_questions SET hidden = ? WHERE id = ?"
                : "UPDATE product_answers SET hidden = ? WHERE id = ?", hide, id);
        int dismissed = 0;
        if (!hide) {
            dismissed = jdbc.update(question ? "DELETE FROM product_qa_reports WHERE question_id = ?"
                    : "DELETE FROM product_qa_reports WHERE answer_id = ?", id);
        }
        if (hide && !wasHidden) {
            notifications.notify((String) row.get("user_id"), "MODERATION",
                    question ? "Întrebarea ta a fost ascunsă de un moderator" : "Răspunsul tău a fost ascuns de un moderator",
                    (question ? "Întrebarea" : "Răspunsul") + " despre „" + row.get("reward_name")
                            + "” nu respectă regulile comunității" + (why != null ? ": " + why : "."),
                    "🛡️", "#/produs/" + row.get("reward_id"));
        }
        String target = question ? "QUESTION" : "ANSWER";
        audit.record(target + (hide ? "_HIDE" : "_APPROVE"), target, id,
                (why != null ? why : "") + (dismissed > 0 ? " (" + dismissed + " rapoarte închise)" : ""));
        return Map.of("success", true, "hidden", hide, "reportsDismissed", dismissed,
                "message", hide ? (question ? "Întrebarea a fost ascunsă." : "Răspunsul a fost ascuns.")
                        : (question ? "Întrebarea este vizibilă" : "Răspunsul este vizibil") + ", iar rapoartele au fost închise.");
    }

    // ------------------------------------------------------------------ anunturi

    @Transactional
    public Map<String, Object> broadcast(String rawTitle, String rawBody, String rawLink) {
        String title = InputSanitizer.cleanText(rawTitle, 3, 140, "Titlul");
        String body = InputSanitizer.cleanOptional(rawBody, 500, "Mesajul");
        String link = rawLink == null || rawLink.isBlank() ? null : rawLink.trim();
        if (link != null && !link.matches("^#/[A-Za-z0-9/_-]{0,120}$")) {
            throw ApiException.badRequest("Link-ul trebuie să fie o pagină din site (ex: #/magazin).");
        }
        int sent = jdbc.update("""
                INSERT INTO notifications (id, user_id, type, title, body, icon, link, is_read, created_at)
                SELECT 'ntf-' || replace(gen_random_uuid()::text, '-', ''), u.id, 'ANNOUNCEMENT', ?, ?, '📣', ?, false, ?
                FROM users u LEFT JOIN notification_preferences p ON p.user_id = u.id
                WHERE NOT u.banned AND coalesce(p.announcements, true)""", title, body, link, Timestamp.from(time.now()));
        audit.record("BROADCAST", "NOTIFICATION", null, title + " → " + sent + " membri");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("success", true);
        r.put("recipients", sent);
        r.put("message", "Anunț trimis către " + sent + " membri.");
        return r;
    }

    // ------------------------------------------------------------------ anunturi tintite

    public record AnnouncementForm(String title, String body, String link, String guild, String minTier, Boolean verifiedOnly,
                                   String previewVersion) {}

    private record Audience(String title, String body, String link, String guild, String minTier, int minXp, boolean verifiedOnly) {}

    private static final String AUDIENCE_SQL = """
            FROM users u LEFT JOIN notification_preferences p ON p.user_id = u.id
            WHERE NOT u.banned AND coalesce(p.announcements, true)
              AND (CAST(? AS varchar) IS NULL OR coalesce(u.guild_id, 'JAVA_KNIGHTS') = ?)
              AND u.total_points_earned >= ?
              AND (NOT ? OR u.email_verified_at IS NOT NULL)""";

    private Audience audience(AnnouncementForm f) {
        if (f == null) {
            throw ApiException.badRequest("Completează anunțul.");
        }
        String title = InputSanitizer.cleanText(f.title(), 3, 140, "Titlul");
        String body = InputSanitizer.cleanOptional(f.body(), 500, "Mesajul");
        String link = f.link() == null || f.link().isBlank() ? null : f.link().trim();
        if (link != null && !link.matches("^#/[A-Za-z0-9/_-]{0,120}$")) {
            throw ApiException.badRequest("Link-ul trebuie să fie o pagină din site (ex: #/magazin).");
        }
        String guild = f.guild() == null || f.guild().isBlank() ? null : f.guild().trim().toUpperCase(Locale.ROOT);
        if (guild != null && GuildService.byId(guild) == null) {
            throw ApiException.badRequest("Breaslă invalidă.");
        }
        String tierCode = f.minTier() == null || f.minTier().isBlank() ? null : f.minTier().trim().toUpperCase(Locale.ROOT);
        Tiers.Tier tier = tierCode == null ? null : Tiers.ALL.stream().filter(t -> t.code().equals(tierCode)).findFirst()
                .orElseThrow(() -> ApiException.badRequest("Nivel minim invalid."));
        return new Audience(title, body, link, guild, tier == null ? null : tier.code(), tier == null ? 0 : tier.minXp(),
                Boolean.TRUE.equals(f.verifiedOnly()));
    }

    private int countRecipients(Audience a) {
        Integer n = jdbc.queryForObject("SELECT count(*) " + AUDIENCE_SQL, Integer.class, a.guild(), a.guild(), a.minXp(), a.verifiedOnly());
        return n == null ? 0 : n;
    }

    /** The version binds the exact content and audience size the administrator confirmed. */
    private static String previewVersion(Audience a, int recipients) {
        String canonical = String.join("\u001f", a.title(), a.body() == null ? "\u0000" : a.body(), String.valueOf(a.link()), String.valueOf(a.guild()),
                String.valueOf(a.minTier()), String.valueOf(a.verifiedOnly()), String.valueOf(recipients));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 indisponibil", e);
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> previewAnnouncement(AnnouncementForm form) {
        Audience a = audience(form);
        int recipients = countRecipients(a);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("recipients", recipients);
        out.put("previewVersion", previewVersion(a, recipients));
        out.put("title", a.title());
        out.put("body", a.body());
        out.put("link", a.link());
        out.put("guild", a.guild());
        out.put("minTier", a.minTier());
        out.put("verifiedOnly", a.verifiedOnly());
        return out;
    }

    @Transactional
    public Map<String, Object> sendAnnouncement(AnnouncementForm form) {
        audit.lockActor();
        Audience a = audience(form);
        if (form.previewVersion() == null || !form.previewVersion().matches("[0-9a-f]{64}")) {
            throw ApiException.badRequest("ANNOUNCEMENT_PREVIEW_REQUIRED", "Previzualizează anunțul și confirmă destinatarii înainte de trimitere.");
        }
        int expected = countRecipients(a);
        if (!previewVersion(a, expected).equals(form.previewVersion())) {
            throw new ApiException(HttpStatus.CONFLICT, "ANNOUNCEMENT_CHANGED",
                    "Conținutul sau numărul destinatarilor s-a schimbat de la previzualizare. Previzualizează din nou.");
        }
        Timestamp now = Timestamp.from(time.now());
        int sent = jdbc.update("""
                INSERT INTO notifications (id, user_id, type, title, body, icon, link, is_read, created_at)
                SELECT 'ntf-' || replace(gen_random_uuid()::text, '-', ''), u.id, 'ANNOUNCEMENT', ?, ?, '📣', ?, false, ?
                """ + AUDIENCE_SQL, a.title(), a.body(), a.link(), now, a.guild(), a.guild(), a.minXp(), a.verifiedOnly());
        if (sent != expected) {
            throw ApiException.conflict("ANNOUNCEMENT_CHANGED",
                    "Numărul destinatarilor s-a schimbat de la previzualizare. Previzualizează din nou.");
        }
        String id = Ids.prefixed("ann-");
        jdbc.update("""
                INSERT INTO admin_announcements (id, admin_id, title, body, link, target_guild, min_tier, verified_only, recipients_count, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", id, audit.actorId(), a.title(), a.body(), a.link(), a.guild(), a.minTier(),
                a.verifiedOnly(), sent, now);
        List<String> filters = new ArrayList<>();
        if (a.guild() != null) filters.add("breasla " + a.guild());
        if (a.minTier() != null) filters.add("nivel " + a.minTier() + "+");
        if (a.verifiedOnly()) filters.add("doar email confirmat");
        audit.record("ANNOUNCEMENT_SEND", "ANNOUNCEMENT", id, a.title() + " → " + sent + " membri"
                + (filters.isEmpty() ? "" : " (" + String.join(", ", filters) + ")"));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("success", true);
        r.put("id", id);
        r.put("recipients", sent);
        r.put("message", "Anunț trimis către " + sent + " membri.");
        return r;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> announcements() {
        return jdbc.queryForList("""
                SELECT a.id, a.title, a.body, a.link, a.target_guild, a.min_tier, a.verified_only, a.recipients_count, a.created_at,
                       u.name AS admin_name
                FROM admin_announcements a LEFT JOIN users u ON u.id = a.admin_id
                ORDER BY a.created_at DESC, a.id DESC LIMIT 50""");
    }
}
