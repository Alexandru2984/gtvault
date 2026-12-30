package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import gtshop.support.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

class AdminAnnouncementsAndEligibilityIntegrationTest extends AbstractIntegrationTest {
    private TestUser admin;
    private String product;

    @BeforeEach
    void administrator() throws Exception {
        admin = register();
        promoteToAdmin(admin);
    }

    @AfterEach
    void retireProduct() {
        if (product != null) jdbc.update("UPDATE rewards SET active = false WHERE id = ?", product);
    }

    private int announcements(TestUser u) {
        Integer c = jdbc.queryForObject("select count(*) from notifications where user_id = ? and type = 'ANNOUNCEMENT'", Integer.class, u.id());
        return c == null ? 0 : c;
    }

    @Test
    void targetedAnnouncementRequiresAFreshPreviewAndReachesOnlyTheChosenAudience() throws Exception {
        TestUser python = register();
        TestUser pythonLow = register();
        TestUser java = register();
        TestUser unverified = registerUnverified(uniqueEmail(), "Neconfirmat Anunt", null);
        jdbc.update("update users set guild_id = 'PYTHON_WIZARDS', total_points_earned = 3000 where id in (?, ?)", python.id(), unverified.id());
        jdbc.update("update users set guild_id = 'PYTHON_WIZARDS', total_points_earned = 10 where id = ?", pythonLow.id());
        jdbc.update("update users set guild_id = 'JAVA_KNIGHTS', total_points_earned = 9000 where id = ?", java.id());

        Map<String, Object> form = new HashMap<>(Map.of("title", "Sesiune live Python " + UUID.randomUUID().toString().substring(0, 6),
                "body", "Ne vedem joi la 19:00.", "link", "#/trasee", "guild", "PYTHON_WIZARDS", "minTier", "GOLD", "verifiedOnly", true));
        TestUser user = register();
        mvc.perform(postJson("/api/admin/announcements/preview", user, form)).andExpect(status().isForbidden());
        mvc.perform(postJson("/api/admin/announcements/preview", admin, Map.of("title", "Salut", "guild", "HACKERS"))).andExpect(status().isBadRequest());
        mvc.perform(postJson("/api/admin/announcements/preview", admin, Map.of("title", "Salut", "link", "https://evil.example"))).andExpect(status().isBadRequest());

        mvc.perform(postJson("/api/admin/announcements", admin, form)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("ANNOUNCEMENT_PREVIEW_REQUIRED"));
        JsonNode preview = readJson(mvc.perform(postJson("/api/admin/announcements/preview", admin, form)).andExpect(status().isOk()).andReturn());
        int recipients = preview.path("recipients").asInt();
        assertThat(recipients).isGreaterThanOrEqualTo(1);
        Map<String, Object> emptyBody = new HashMap<>(form);
        emptyBody.remove("body");
        JsonNode emptyPreview = readJson(mvc.perform(postJson("/api/admin/announcements/preview", admin, emptyBody)).andExpect(status().isOk()).andReturn());
        emptyBody.put("body", "null");
        JsonNode textPreview = readJson(mvc.perform(postJson("/api/admin/announcements/preview", admin, emptyBody)).andExpect(status().isOk()).andReturn());
        assertThat(emptyPreview.path("previewVersion").asText()).isNotEqualTo(textPreview.path("previewVersion").asText());

        // Audience grows after preview: the confirmation no longer matches.
        jdbc.update("update users set guild_id = 'PYTHON_WIZARDS', total_points_earned = 2600 where id = ?", user.id());
        Map<String, Object> stale = new HashMap<>(form);
        stale.put("previewVersion", preview.path("previewVersion").asText());
        mvc.perform(postJson("/api/admin/announcements", admin, stale)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ANNOUNCEMENT_CHANGED"));
        Map<String, Object> edited = new HashMap<>(form);
        edited.put("title", "Alt titlu");
        edited.put("previewVersion", preview.path("previewVersion").asText());
        jdbc.update("update users set guild_id = 'JAVA_KNIGHTS', total_points_earned = 0 where id = ?", user.id());
        mvc.perform(postJson("/api/admin/announcements", admin, edited)).andExpect(status().isConflict());

        JsonNode sent = readJson(mvc.perform(postJson("/api/admin/announcements", admin, stale)).andExpect(status().isOk()).andReturn());
        assertThat(sent.path("recipients").asInt()).isEqualTo(recipients);
        assertThat(announcements(python)).isEqualTo(1);
        assertThat(announcements(pythonLow)).isZero();
        assertThat(announcements(java)).isZero();
        assertThat(announcements(unverified)).isZero();

        String id = sent.path("id").asText();
        JsonNode history = readJson(mvc.perform(getAs("/api/admin/announcements", admin)).andExpect(status().isOk()).andReturn());
        assertThat(history.toString()).contains(id, "PYTHON_WIZARDS");
        assertThat(jdbc.queryForObject("select count(*) from admin_audit_log where action = 'ANNOUNCEMENT_SEND' and target_id = ? and admin_id = ?",
                Integer.class, id, admin.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select recipients_count from admin_announcements where id = ?", Integer.class, id)).isEqualTo(recipients);
    }

    @Test
    void activityThresholdsAreEditableVersionedAndEnforcedAtCheckout() throws Exception {
        Map<String, Object> create = new HashMap<>(Map.of("name", "Licen\u021b\u0103 sintetic\u0103 premium", "description", "Descriere sintetic\u0103 premium",
                "fullDescription", "Detalii sintetice complete", "price", 100, "category", "Teste", "stockCount", 50,
                "image", "images/products/cv.svg", "fulfillment", "DIGITAL", "active", true, "maxPerOrder", 5));
        create.put("minXp", -1);
        mvc.perform(postJson("/api/admin/rewards", admin, create)).andExpect(status().isBadRequest());
        create.put("minXp", 500);
        create.put("minActivityDays", 366);
        mvc.perform(postJson("/api/admin/rewards", admin, create)).andExpect(status().isBadRequest());
        create.put("minActivityDays", 2);
        product = readJson(mvc.perform(postJson("/api/admin/rewards", admin, create)).andExpect(status().isCreated()).andReturn()).path("id").asText();

        mvc.perform(getAs("/api/rewards/" + product, null)).andExpect(jsonPath("$.reward.minXp").value(500))
                .andExpect(jsonPath("$.reward.minActivityDays").value(2));

        TestUser buyer = register();
        setPoints(buyer, 10_000);
        mvc.perform(postJson("/api/cart/items", buyer, Map.of("rewardId", product, "quantity", 1))).andExpect(status().isOk());
        mvc.perform(postJson("/api/checkout", buyer, Map.of()).header("Idempotency-Key", "elig-" + UUID.randomUUID()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("CART_INVALID"));

        // XP alone is not enough: the activity must span two distinct days of XP-earning entries.
        jdbc.update("update users set total_points_earned = 800 where id = ?", buyer.id());
        mvc.perform(postJson("/api/checkout", buyer, Map.of()).header("Idempotency-Key", "elig-" + UUID.randomUUID()))
                .andExpect(status().isConflict());
        // Same UTC date but two distinct calendar days in the community time zone.
        for (Instant activity : new Instant[]{Instant.parse("2026-11-07T21:59:00Z"), Instant.parse("2026-11-07T22:01:00Z")}) {
            jdbc.update("""
                    INSERT INTO point_transactions (id, user_id, type, amount, balance_after, created_at, description)
                    VALUES (?, ?, 'DAILY_STREAK', 0, ?, ?, 'Activitate sintetic\u0103')""",
                    "tx-" + UUID.randomUUID(), buyer.id(), 10_000, Timestamp.from(activity));
        }
        // amount 0 entries do not count as earned activity
        mvc.perform(postJson("/api/checkout", buyer, Map.of()).header("Idempotency-Key", "elig-" + UUID.randomUUID()))
                .andExpect(status().isConflict());
        jdbc.update("update point_transactions set amount = 1, balance_after = balance_after where user_id = ? and description = 'Activitate sintetic\u0103'", buyer.id());
        mvc.perform(postJson("/api/checkout", buyer, Map.of()).header("Idempotency-Key", "elig-" + UUID.randomUUID()))
                .andExpect(status().isOk());

        JsonNode editor = readJson(mvc.perform(getAs("/api/admin/rewards/" + product, admin)).andExpect(status().isOk()).andReturn());
        String version = editor.path("version").asText();
        mvc.perform(authed(put("/api/admin/rewards/" + product).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("version", version, "minXp", 0, "minActivityDays", 0))), admin)).andExpect(status().isOk());
        mvc.perform(authed(put("/api/admin/rewards/" + product).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("version", version, "minXp", 9))), admin)).andExpect(status().isConflict());
        mvc.perform(getAs("/api/rewards/" + product, null)).andExpect(jsonPath("$.reward.minXp").value(0));
    }

    @Test
    void ledgerIntegrityFlagsADirectBalanceEditAndTheOrdersCsvIsSafe() throws Exception {
        TestUser user = register();
        mvc.perform(getAs("/api/admin/ledger-integrity", user)).andExpect(status().isForbidden());
        JsonNode before = readJson(mvc.perform(getAs("/api/admin/ledger-integrity", admin)).andExpect(status().isOk()).andReturn());
        assertThat(before.path("sampleUserIds").toString()).doesNotContain(user.id());

        TestUser tampered = register();
        jdbc.update("update users set activity_points = activity_points + 7 where id = ?", tampered.id());
        JsonNode after = readJson(mvc.perform(getAs("/api/admin/ledger-integrity", admin)).andExpect(status().isOk()).andReturn());
        assertThat(after.path("discrepancies").asInt()).isEqualTo(before.path("discrepancies").asInt() + 1);
        assertThat(after.path("healthy").asBoolean()).isFalse();
        mvc.perform(getAs("/api/admin/stats", admin)).andExpect(jsonPath("$.economy.ledgerHealthy").value(false));
        jdbc.update("update users set activity_points = activity_points - 7 where id = ?", tampered.id());

        // A buyer name that looks like a spreadsheet formula must be neutralised in the export.
        TestUser buyer = register();
        setPoints(buyer, 20_000);
        jdbc.update("update rewards set stock_count = 300, in_stock = true where id = 'rew-sticker'");
        mvc.perform(postJson("/api/cart/items", buyer, Map.of("rewardId", "rew-sticker", "quantity", 1))).andExpect(status().isOk());
        String orderId = readJson(mvc.perform(postJson("/api/checkout", buyer, Map.of("shipping", Map.of("name", "=HYPERLINK(\"http://x\")",
                "phone", "0722123456", "address", "Str. Secret\u0103 nr. 9", "city", "Cluj-Napoca", "county", "Cluj", "postalCode", "400001")))
                .header("Idempotency-Key", "csv-" + UUID.randomUUID())).andExpect(status().isOk()).andReturn()).at("/order/id").asText();
        // Historical rows can contain Unicode whitespace and an embedded BOM.
        jdbc.update("UPDATE orders SET shipping_city = ?, shipping_county = ? WHERE id = ?",
                "\uFEFF\u00A0=1+1", "\u00A0\u2003@SUM(1)", orderId);

        mvc.perform(getAs("/api/admin/orders/export.csv", user)).andExpect(status().isForbidden());
        mvc.perform(getAs("/api/admin/orders/export.csv?status=HACK", admin)).andExpect(status().isBadRequest());
        var response = mvc.perform(getAs("/api/admin/orders/export.csv?status=PLACED", admin)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("attachment")))
                .andReturn().getResponse();
        assertThat(response.getContentType()).startsWith("text/csv");
        String csv = new String(response.getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFF").contains(orderId).contains("\"'=HYPERLINK(\"\"http://x\"\")\"");
        assertThat(csv).contains("\"'\uFEFF\u00A0=1+1\"", "\"'\u00A0\u2003@SUM(1)\"");
        assertThat(csv).doesNotContain(buyer.email()).doesNotContain("0722123456").doesNotContain("Secret\u0103");
        assertThat(jdbc.queryForObject("select count(*) from admin_audit_log where action = 'ORDERS_EXPORT_CSV' and admin_id = ?",
                Integer.class, admin.id())).isEqualTo(1);
    }
}
