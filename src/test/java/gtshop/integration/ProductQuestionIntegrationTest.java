package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import gtshop.service.ProductQuestionService;
import gtshop.support.AbstractIntegrationTest;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Intrebari si raspunsuri pe produse. Fiecare test foloseste alt produs, pentru ca baza de date
 * este comuna tuturor testelor de integrare.
 */
class ProductQuestionIntegrationTest extends AbstractIntegrationTest {

    private void grant(TestUser u, String rewardId, String status) {
        String orderId = "ORD-Q" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.update("insert into orders (id, user_id, status, subtotal, total, created_at, updated_at) values (?, ?, ?, 0, 0, ?, ?)",
                orderId, u.id(), status, now, now);
        jdbc.update("""
                insert into purchase_records (id, order_id, user_id, reward_id, reward_name, quantity, unit_price, points_spent,
                                              status, purchase_date, fulfillment)
                select ?, ?, ?, id, name, 1, price, price, ?, ?, fulfillment from rewards where id = ?""",
                "pur-" + UUID.randomUUID(), orderId, u.id(), status, now, rewardId);
    }

    private ResultActions ask(TestUser u, String rewardId, String body) throws Exception {
        return mvc.perform(postJson("/api/rewards/" + rewardId + "/questions", u, Map.of("body", body)));
    }

    private String askOk(TestUser u, String rewardId, String body) throws Exception {
        return readJson(ask(u, rewardId, body).andExpect(status().isCreated()).andReturn()).path("id").asText();
    }

    private ResultActions answer(TestUser u, String questionId, String body) throws Exception {
        return mvc.perform(postJson("/api/questions/" + questionId + "/answers", u, Map.of("body", body)));
    }

    private JsonNode answerOk(TestUser u, String questionId, String body) throws Exception {
        return readJson(answer(u, questionId, body).andExpect(status().isCreated()).andReturn());
    }

    private JsonNode list(String rewardId, TestUser viewer) throws Exception {
        return readJson(mvc.perform(getAs("/api/rewards/" + rewardId + "/questions?size=20", viewer))
                .andExpect(status().isOk()).andReturn());
    }

    private int notifications(TestUser u, String type) {
        Integer n = jdbc.queryForObject("select count(*) from notifications where user_id = ? and type = ?", Integer.class, u.id(), type);
        return n == null ? 0 : n;
    }

    private int helpfulCount(String answerId) {
        Integer n = jdbc.queryForObject("select helpful_count from product_answers where id = ?", Integer.class, answerId);
        return n == null ? 0 : n;
    }

    @Test
    void questionsGetVerifiedAndOfficialAnswersWithoutLeakingPrivateData() throws Exception {
        TestUser asker = register();
        TestUser buyer = register();
        TestUser visitor = register();
        TestUser admin = register();
        TestUser adminWithoutMfa = register();
        grant(buyer, "rew-agenda", "DELIVERED");
        grant(visitor, "rew-agenda", "SHIPPED"); // inca nelivrat: nu este cumparator verificat
        promoteToAdmin(admin);
        jdbc.update("update users set role = 'ADMIN' where id = ?", adminWithoutMfa.id());

        mvc.perform(postJson("/api/rewards/rew-agenda/questions", null, Map.of("body", "Are foi liniate sau dictando?")))
                .andExpect(status().isUnauthorized());
        ask(asker, "rew-agenda", "Scurt?").andExpect(status().isBadRequest());
        ask(asker, "rew-agenda", "x".repeat(ProductQuestionService.QUESTION_MAX + 1)).andExpect(status().isBadRequest());
        ask(asker, "nu-exista", "Are foi liniate sau dictando?").andExpect(status().isNotFound());
        String q = askOk(asker, "rew-agenda", "Are foi liniate sau dictando?");
        TestUser ghost = register();
        askOk(ghost, "rew-agenda", "Întrebare de la un cont suspendat ulterior?");
        jdbc.update("update users set banned = true where id = ?", ghost.id()); // nu apare si nu se numara
        ask(asker, "rew-agenda", "ARE FOI LINIATE SAU DICTANDO?").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("DUPLICATE_QUESTION"));

        answer(asker, q, "Răspund singur.").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("OWN_QUESTION"));
        JsonNode fromBuyer = answerOk(buyer, q, "Liniate, cu 160 de pagini.");
        assertThat(fromBuyer.path("verified").asBoolean()).isTrue();
        assertThat(fromBuyer.path("official").asBoolean()).isFalse();
        answer(buyer, q, "Încă un răspuns.").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_ANSWERED"));
        assertThat(answerOk(visitor, q, "Cred că sunt liniate.").path("verified").asBoolean()).isFalse();
        assertThat(answerOk(adminWithoutMfa, q, "Fără 2FA nu e oficial.").path("official").asBoolean()).isFalse();
        JsonNode official = answerOk(admin, q, "Sunt liniate, format A5.");
        assertThat(official.path("official").asBoolean()).isTrue();
        assertThat(notifications(asker, "QA")).isEqualTo(4);

        // Listarea publica: raspunsul oficial primul, apoi cele votate, fara email sau id-uri private.
        jdbc.update("update users set public_profile = false where id = ?", asker.id());
        JsonNode anon = list("rew-agenda", null);
        assertThat(anon.path("total").asInt()).isEqualTo(1);
        JsonNode item = anon.at("/items/0");
        assertThat(item.path("id").asText()).isEqualTo(q);
        assertThat(item.path("answerCount").asInt()).isEqualTo(4);
        assertThat(item.path("mine").asBoolean()).isFalse();
        assertThat(item.at("/answers/0/id").asText()).isEqualTo(official.path("id").asText());
        assertThat(item.at("/author/id").isNull() || item.at("/author/id").isMissingNode()).isTrue();
        assertThat(anon.toString()).doesNotContain(asker.email()).doesNotContain(buyer.email()).doesNotContain("password");
        assertThat(list("rew-agenda", asker).at("/items/0/mine").asBoolean()).isTrue();
        assertThat(list("rew-agenda", asker).at("/items/0/author/id").asText()).isEqualTo(asker.id());
        jdbc.update("update users set public_profile = true where id = ?", asker.id());
        assertThat(list("rew-agenda", null).at("/items/0/author/id").asText()).isEqualTo(asker.id());

        // Un cont suspendat dispare din discutie impreuna cu raspunsurile lui.
        jdbc.update("update users set banned = true where id = ?", visitor.id());
        assertThat(list("rew-agenda", null).at("/items/0/answerCount").asInt()).isEqualTo(3);
        mvc.perform(getAs("/api/rewards/nu-exista/questions", null)).andExpect(status().isNotFound());

        // Preferinta „comunitate” oprita: fara notificari noi de raspuns.
        mvc.perform(authed(put("/api/notifications/preferences").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("wishlistSales", true, "wishlistStock", true, "progress", true,
                        "community", false, "announcements", true))), asker)).andExpect(status().isOk());
        TestUser late = register();
        answerOk(late, q, "Și eu le am, sunt liniate.");
        assertThat(notifications(asker, "QA")).isEqualTo(4);
    }

    @Test
    void helpfulVotesAreToggledAtomicallyAndReorderAnswers() throws Exception {
        TestUser asker = register();
        TestUser first = register();
        TestUser second = register();
        String q = askOk(asker, "rew-sticker", "Stickerul rezistă la apă?");
        String a1 = answerOk(first, q, "Da, e laminat.").path("id").asText();
        clock.advance(java.time.Duration.ofMinutes(1)); // la voturi egale, primul raspuns ramane primul
        String a2 = answerOk(second, q, "Rezistă și în mașina de spălat vase.").path("id").asText();

        mvc.perform(postJson("/api/answers/" + a1 + "/helpful", first, null)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("OWN_ANSWER"));
        mvc.perform(postJson("/api/answers/" + a2 + "/helpful", asker, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.helpful").value(true)).andExpect(jsonPath("$.helpfulCount").value(1));
        assertThat(list("rew-sticker", null).at("/items/0/answers/0/id").asText()).isEqualTo(a2);
        assertThat(list("rew-sticker", asker).at("/items/0/answers/0/votedHelpful").asBoolean()).isTrue();
        mvc.perform(postJson("/api/answers/" + a2 + "/helpful", asker, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.helpful").value(false)).andExpect(jsonPath("$.helpfulCount").value(0));
        assertThat(list("rew-sticker", null).at("/items/0/answers/0/id").asText()).isEqualTo(a1);
        mvc.perform(postJson("/api/answers/ans-nu-exista/helpful", asker, null)).andExpect(status().isNotFound());

        // Voturi simultane de la conturi diferite: contorul ramane egal cu numarul de voturi.
        List<TestUser> voters = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            voters.add(register());
        }
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (TestUser v : voters) {
                calls.add(() -> mvc.perform(postJson("/api/answers/" + a1 + "/helpful", v, null)).andReturn().getResponse().getStatus());
            }
            for (Future<Integer> f : pool.invokeAll(calls)) {
                assertThat(f.get()).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(helpfulCount(a1)).isEqualTo(6);

        // Contul unui votant sters: votul lui nu mai este numarat.
        mvc.perform(postJson("/api/user/account/delete", voters.get(0),
                Map.of("password", "Parola-Sigura-123", "confirmation", "STERGE"))).andExpect(status().isOk());
        assertThat(helpfulCount(a1)).isEqualTo(5);
    }

    @Test
    void dailyCapsLimitQuestionsAndAnswers() throws Exception {
        TestUser u = register();
        for (int i = 0; i < ProductQuestionService.DAILY_QUESTIONS; i++) {
            askOk(u, "rew-mouse", "Întrebarea numărul " + i + " despre mouse?");
        }
        ask(u, "rew-mouse", "Încă o întrebare despre mouse?").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("DAILY_LIMIT_REACHED"));
        advanceDays(1);
        askOk(u, "rew-mouse", "O întrebare nouă a doua zi?");
    }

    @Test
    void reportsReachModerationAndHiddenContentDisappears() throws Exception {
        TestUser asker = register();
        TestUser spammer = register();
        TestUser reporter = register();
        TestUser admin = register();
        promoteToAdmin(admin);
        String q = askOk(asker, "rew-templatecv", "Template-ul este în format Word?");
        String unanswered = askOk(reporter, "rew-templatecv", "Se poate folosi pentru mai multe joburi?");
        String spam = answerOk(spammer, q, "Cumpără urmăritori ieftini aici!").path("id").asText();

        mvc.perform(postJson("/api/answers/" + spam + "/report", reporter, Map.of("reason", "nu-place")))
                .andExpect(status().isBadRequest());
        mvc.perform(postJson("/api/answers/" + spam + "/report", spammer, Map.of("reason", "SPAM")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("OWN_CONTENT"));
        mvc.perform(postJson("/api/answers/" + spam + "/report", reporter, Map.of("reason", "spam"))).andExpect(status().isOk());
        mvc.perform(postJson("/api/answers/" + spam + "/report", reporter, Map.of("reason", "SPAM"))).andExpect(status().isOk());
        mvc.perform(postJson("/api/answers/" + spam + "/report", asker, Map.of("reason", "OFFENSIVE"))).andExpect(status().isOk());
        mvc.perform(postJson("/api/questions/" + q + "/report", reporter, Map.of("reason", "OFF_TOPIC"))).andExpect(status().isOk());

        mvc.perform(getAs("/api/admin/qa/reported", reporter)).andExpect(status().isForbidden());
        JsonNode reported = readJson(mvc.perform(getAs("/api/admin/qa/reported", admin)).andExpect(status().isOk()).andReturn());
        JsonNode top = reported.get(0);
        assertThat(top.path("id").asText()).isEqualTo(spam);
        assertThat(top.path("kind").asText()).isEqualTo("answer");
        assertThat(top.path("reports").asInt()).isEqualTo(2);
        assertThat(top.path("question").asText()).isEqualTo("Template-ul este în format Word?");
        JsonNode stats = readJson(mvc.perform(getAs("/api/admin/stats", admin)).andExpect(status().isOk()).andReturn());
        assertThat(stats.at("/community/reportedQa").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(stats.at("/community/unansweredQuestions").asInt()).isGreaterThanOrEqualTo(1);
        JsonNode open = readJson(mvc.perform(getAs("/api/admin/qa/unanswered", admin)).andExpect(status().isOk()).andReturn());
        assertThat(open.findValues("id").stream().map(JsonNode::asText).toList()).contains(unanswered).doesNotContain(q);

        mvc.perform(postJson("/api/admin/answers/" + spam + "/moderate", admin, Map.of("hidden", true, "reason", "Spam")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hidden").value(true));
        assertThat(notifications(spammer, "MODERATION")).isEqualTo(1);
        assertThat(list("rew-templatecv", null).toString()).doesNotContain(spam);
        mvc.perform(postJson("/api/answers/" + spam + "/helpful", reporter, null)).andExpect(status().isNotFound());
        // Ascunderea singurului raspuns readuce intrebarea in lista celor fara raspuns.
        open = readJson(mvc.perform(getAs("/api/admin/qa/unanswered", admin)).andReturn());
        assertThat(open.findValues("id").stream().map(JsonNode::asText).toList()).contains(q);

        // Intrebarea raportata este verificata si aprobata: rapoartele se inchid.
        mvc.perform(postJson("/api/admin/questions/" + q + "/moderate", admin, Map.of("hidden", false)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reportsDismissed").value(1));
        assertThat(jdbc.queryForObject("select count(*) from product_qa_reports where question_id = ?", Integer.class, q)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from admin_audit_log where target_id = ? and action = 'ANSWER_HIDE'",
                Integer.class, spam)).isEqualTo(1);

        mvc.perform(postJson("/api/admin/questions/" + q + "/moderate", admin, Map.of("hidden", true)))
                .andExpect(status().isOk());
        assertThat(list("rew-templatecv", null).toString()).doesNotContain(q);
        answer(reporter, q, "Răspuns la o întrebare ascunsă.").andExpect(status().isNotFound());
        mvc.perform(postJson("/api/admin/questions/q-nu-exista/moderate", admin, Map.of("hidden", true)))
                .andExpect(status().isNotFound());
    }

    @Test
    void authorsCanDeleteOnlyTheirOwnContentAndExportIt() throws Exception {
        TestUser asker = register();
        TestUser other = register();
        String q = askOk(asker, "rew-meet", "Evenimentul are loc online sau fizic?");
        String a = answerOk(other, q, "Fizic, la sediul din București.").path("id").asText();
        mvc.perform(postJson("/api/answers/" + a + "/helpful", asker, null)).andExpect(status().isOk());
        mvc.perform(postJson("/api/answers/" + a + "/report", asker, Map.of("reason", "OTHER"))).andExpect(status().isOk());

        JsonNode export = readJson(mvc.perform(getAs("/api/user/export", asker)).andExpect(status().isOk()).andReturn());
        assertThat(export.path("product_questions")).hasSize(1);
        assertThat(export.path("product_answer_votes")).hasSize(1);
        assertThat(export.path("product_qa_reports")).hasSize(1);
        assertThat(readJson(mvc.perform(getAs("/api/user/export", other)).andReturn()).path("product_answers")).hasSize(1);

        mvc.perform(authed(delete("/api/answers/" + a), asker)).andExpect(status().isNotFound());
        mvc.perform(authed(delete("/api/questions/" + q), other)).andExpect(status().isNotFound());
        mvc.perform(authed(delete("/api/answers/" + a), other)).andExpect(status().isOk());
        assertThat(list("rew-meet", null).at("/items/0/answerCount").asInt()).isZero();
        String a2 = answerOk(other, q, "Corectez: este fizic.").path("id").asText();
        mvc.perform(authed(delete("/api/questions/" + q), asker)).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from product_answers where id = ?", Integer.class, a2)).isZero();
        assertThat(list("rew-meet", null).path("total").asInt()).isZero();
    }
}
