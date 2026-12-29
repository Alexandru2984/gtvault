package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import gtshop.service.ScheduledDealAlerts;
import gtshop.support.AbstractIntegrationTest;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

class CollectionsAndRoadmapIntegrationTest extends AbstractIntegrationTest {
    @Autowired
    private ScheduledDealAlerts scheduledDeals;

    private final List<String> createdProducts = new ArrayList<>();

    @AfterEach
    void cleanupFixtures() {
        for (String id : createdProducts) {
            jdbc.update("UPDATE flash_deals SET starts_at = ?, ends_at = ? WHERE reward_id = ?",
                    Timestamp.from(START.minusSeconds(60)), Timestamp.from(START.minusSeconds(1)), id);
            jdbc.update("UPDATE rewards SET active = false WHERE id = ?", id);
        }
    }

    @Test
    void scheduledFlashDealsAndSavingGoalsReceiveDeduplicatedAlerts() throws Exception {
        TestUser admin = register();
        promoteToAdmin(admin);
        String rewardId = readJson(mvc.perform(postJson("/api/admin/rewards", admin, Map.of(
                "name", "Curs Arhitectură Cloud",
                "description", "Curs intensiv pentru testarea ofertelor programate",
                "fullDescription", "Descriere completă pentru testarea notificărilor deduplicate.",
                "price", 1400,
                "category", "Premii digitale",
                "stockCount", 10,
                "active", true,
                "fulfillment", "DIGITAL"))).andExpect(status().isCreated()).andReturn()).path("id").asText();
        createdProducts.add(rewardId);

        TestUser wisher = register();
        TestUser goalSaver = register();
        TestUser both = register();

        mvc.perform(authed(put("/api/wishlist/" + rewardId), wisher)).andExpect(status().isOk());
        mvc.perform(authed(put("/api/user/saving-goal").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("rewardId", rewardId))), goalSaver)).andExpect(status().isOk());
        mvc.perform(authed(put("/api/wishlist/" + rewardId), both)).andExpect(status().isOk());
        mvc.perform(authed(put("/api/user/saving-goal").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("rewardId", rewardId))), both)).andExpect(status().isOk());

        // Oferta programata in viitor nu trimite notificari la creare.
        String startsAt = clock.instant().plus(Duration.ofHours(2)).toString();
        String endsAt = clock.instant().plus(Duration.ofHours(10)).toString();
        mvc.perform(postJson("/api/admin/flash-deals", admin, Map.of(
                "rewardId", rewardId,
                "discountPercent", 25,
                "startsAt", startsAt,
                "endsAt", endsAt,
                "maxQuantity", 5,
                "perUserLimit", 1))).andExpect(status().isCreated());

        assertThat(scheduledDeals.dispatchDueDeals()).isZero();
        for (TestUser u : List.of(wisher, goalSaver, both)) {
            assertThat(wishlistNotifs(u)).isZero();
        }

        // Cand oferta incepe, atat membrii cu wishlist cat si cei cu obiectiv primesc exact o notificare (fara dubluri).
        clock.advance(Duration.ofHours(3));
        assertThat(scheduledDeals.dispatchDueDeals()).isEqualTo(1);
        assertThat(scheduledDeals.dispatchDueDeals()).isZero();
        assertThat(wishlistNotifs(wisher)).isEqualTo(1);
        assertThat(wishlistNotifs(goalSaver)).isEqualTo(1);
        assertThat(wishlistNotifs(both)).isEqualTo(1);
    }

    @Test
    void collectionsPersonalizedRecommendationsDigitalInstructionsAndRoadmapWork() throws Exception {
        // Anonim: primeste colectiile tematice, fara recomandari personale.
        JsonNode anonCols = readJson(mvc.perform(getAs("/api/rewards/collections", null)).andExpect(status().isOk()).andReturn());
        assertThat(anonCols.path("collections")).hasSize(4);
        assertThat(anonCols.path("recommended")).isEmpty();

        // Utilizator autentificat: primeste recomandari cu explicatie transparenta.
        TestUser user = register();
        mvc.perform(postJson("/api/guilds/select", user, Map.of("guildId", "PYTHON_WIZARDS"))).andExpect(status().isOk());
        JsonNode authedCols = readJson(mvc.perform(getAs("/api/rewards/collections", user)).andExpect(status().isOk()).andReturn());
        assertThat(authedCols.path("recommended")).isNotEmpty();
        assertThat(authedCols.at("/recommended/0/reason").asText()).isNotBlank();

        // Comanda digitala si verificatorul de voucher includ instructiuni specifice premiului.
        setPoints(user, 5000);
        mvc.perform(postJson("/api/cart/items", user, Map.of("rewardId", "rew-mentorat", "quantity", 1))).andExpect(status().isOk());
        JsonNode checkout = readJson(mvc.perform(postJson("/api/checkout", user, Map.of())
                .header("Idempotency-Key", "col-" + UUID.randomUUID())).andExpect(status().isOk()).andReturn());
        assertThat(checkout.at("/order/items/0/redemptionInstructions").asText()).contains("1:1");
        String voucher = checkout.at("/order/items/0/voucherCode").asText();
        mvc.perform(postJson("/api/vouchers/verify", null, Map.of("code", voucher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.instructions").isNotEmpty());

        // Roadmap-ul public si filtrarea propunerilor dupa status si categorie.
        TestUser admin = register();
        promoteToAdmin(admin);
        String pTitle = "Curs Kubernetes Avansat " + UUID.randomUUID().toString().substring(0, 6);
        String propId = readJson(mvc.perform(postJson("/api/proposals", user, Map.of(
                "title", pTitle,
                "category", "Premii digitale",
                "description", "Acces la laborator practic Kubernetes pentru membrii activi.")))
                .andExpect(status().isOk()).andReturn()).at("/proposal/id").asText();
        mvc.perform(postJson("/api/admin/proposals/" + propId + "/status", admin,
                Map.of("status", "APPROVED", "note", "Planificat pentru trimestrul următor"))).andExpect(status().isOk());

        JsonNode roadmap = readJson(mvc.perform(getAs("/api/proposals/roadmap", null)).andExpect(status().isOk()).andReturn());
        assertThat(roadmap.at("/counts/APPROVED").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(roadmap.path("approved").toString()).contains(propId);

        JsonNode filtered = readJson(mvc.perform(getAs("/api/proposals", null)
                        .param("status", "APPROVED")
                        .param("category", "Premii digitale"))
                .andExpect(status().isOk()).andReturn());
        assertThat(filtered.toString()).contains(propId);
        mvc.perform(getAs("/api/proposals?status=INVALID", null)).andExpect(status().isBadRequest());
    }

    private int wishlistNotifs(TestUser user) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id = ? AND type = 'WISHLIST'",
                Integer.class, user.id());
        return count == null ? 0 : count;
    }
}
