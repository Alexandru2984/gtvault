package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import gtshop.game.SkillBank;
import gtshop.support.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

class SkillTrackIntegrationTest extends AbstractIntegrationTest {
    @Autowired
    private SkillBank skillBank;

    private List<Integer> correctAnswers(String moduleId, String userId) {
        var prepared = skillBank.prepareModule(moduleId, userId);
        return prepared.questions().stream().map(SkillBank.PreparedQuestion::correctIndex).toList();
    }

    @Test
    void tracksUnlockSequentiallyAwardBonusOnceAndIncludeGdprAndPublicProfile() throws Exception {
        // Citirea arborelui este publica, fara raspunsuri corecte expuse.
        JsonNode anon = readJson(mvc.perform(getAs("/api/skills", null)).andExpect(status().isOk()).andReturn());
        assertThat(anon.path("tracks")).hasSize(4);
        JsonNode anonMod = readJson(mvc.perform(getAs("/api/skills/modules/java-jvm-core", null)).andExpect(status().isOk()).andReturn());
        assertThat(anonMod.path("questions")).hasSize(3);
        assertThat(anonMod.path("questions").toString()).doesNotContain("correctIndex", "explanation");

        TestUser user = register();
        int startBalance = points(user);

        // Nivelul 2 nu poate fi trimis inaintea promovarii nivelului 1.
        var tier2Prepared = skillBank.prepareModule("java-spring-security", user.id());
        mvc.perform(postJson("/api/skills/modules/java-spring-security/submit", user,
                        Map.of("version", tier2Prepared.version(), "answers", correctAnswers("java-spring-security", user.id()))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("MODULE_LOCKED"));

        // Un raspuns insuficient nu deblocheaza modulul si nu acorda AP.
        var tier1Prepared = skillBank.prepareModule("java-jvm-core", user.id());
        List<Integer> wrongAnswers = tier1Prepared.questions().stream()
                .map(q -> (q.correctIndex() + 1) % q.options().size()).toList();
        mvc.perform(postJson("/api/skills/modules/java-jvm-core/submit", user,
                        Map.of("version", tier1Prepared.version(), "answers", wrongAnswers)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passed").value(false))
                .andExpect(jsonPath("$.rewardPoints").value(0));
        assertThat(points(user)).isEqualTo(startBalance);

        // Trimiterea concurenta a aceluiasi modul acorda AP o singura data.
        List<Integer> right1 = correctAnswers("java-jvm-core", user.id());
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<JsonNode>> tasks = List.of(
                    () -> readJson(mvc.perform(postJson("/api/skills/modules/java-jvm-core/submit", user,
                            Map.of("version", tier1Prepared.version(), "answers", right1))).andExpect(status().isOk()).andReturn()),
                    () -> readJson(mvc.perform(postJson("/api/skills/modules/java-jvm-core/submit", user,
                            Map.of("version", tier1Prepared.version(), "answers", right1))).andExpect(status().isOk()).andReturn()));
            int totalAwarded = 0;
            for (Future<JsonNode> f : pool.invokeAll(tasks)) {
                totalAwarded += f.get().path("rewardPoints").asInt();
            }
            assertThat(totalAwarded).isEqualTo(75);
        } finally {
            pool.shutdownNow();
        }
        // +75 AP modulul 1 + 25 AP insigna SKILL_INITIATE
        assertThat(points(user)).isEqualTo(startBalance + 75 + 25);

        // Promovarea nivelurilor 2 si 3 finalizeaza traseul si acorda bonusul de Arhitect (+125 AP).
        mvc.perform(postJson("/api/skills/modules/java-spring-security/submit", user,
                        Map.of("version", tier2Prepared.version(), "answers", correctAnswers("java-spring-security", user.id()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.passed").value(true)).andExpect(jsonPath("$.rewardPoints").value(100));

        var tier3Prepared = skillBank.prepareModule("java-postgres-concurrency", user.id());
        mvc.perform(postJson("/api/skills/modules/java-postgres-concurrency/submit", user,
                        Map.of("version", tier3Prepared.version(), "answers", correctAnswers("java-postgres-concurrency", user.id()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passed").value(true))
                .andExpect(jsonPath("$.trackMastered").value(true))
                .andExpect(jsonPath("$.trackBonus").value(125))
                .andExpect(jsonPath("$.rewardPoints").value(275));

        // Cota zilnica (max 3 module recompensate/zi) opreste al 4-lea modul pana a doua zi.
        var fe1 = skillBank.prepareModule("fe-esm-async", user.id());
        mvc.perform(postJson("/api/skills/modules/fe-esm-async/submit", user,
                        Map.of("version", fe1.version(), "answers", correctAnswers("fe-esm-async", user.id()))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("DAILY_LIMIT_REACHED"));
        advanceDays(1);
        mvc.perform(postJson("/api/skills/modules/fe-esm-async/submit", user,
                        Map.of("version", fe1.version(), "answers", correctAnswers("fe-esm-async", user.id()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rewardPoints").value(75));

        // Profilul public si exportul GDPR includ progresul din Arborele de Skilluri.
        JsonNode profile = readJson(mvc.perform(getAs("/api/users/" + user.id(), null)).andExpect(status().isOk()).andReturn());
        assertThat(profile.at("/skills/completedModules").asInt()).isEqualTo(4);
        assertThat(profile.at("/skills/dominantTrackId").asText()).isEqualTo("JAVA_BACKEND");

        JsonNode gdpr = readJson(mvc.perform(getAs("/api/user/export", user)).andExpect(status().isOk()).andReturn());
        assertThat(gdpr.path("skill_modules")).hasSize(4);
    }

    @Test
    void bugHunterAwardsFullOrPartialPointsOncePerDayWithoutLeakingSolutionBeforeSubmit() throws Exception {
        TestUser user = register();
        JsonNode state = readJson(mvc.perform(getAs("/api/skills/bug-hunter", user)).andExpect(status().isOk()).andReturn());
        assertThat(state.path("alreadyPlayed").asBoolean()).isFalse();
        assertThat(state.has("buggyLine")).isFalse();
        assertThat(state.has("correctFix")).isFalse();

        var expected = skillBank.bugFor(user.id(), clock.instant().atZone(java.time.ZoneId.of("Europe/Bucharest")).toLocalDate());
        int before = points(user);

        JsonNode res = readJson(mvc.perform(postJson("/api/skills/bug-hunter/submit", user, Map.of(
                "challengeId", expected.source().id(),
                "version", expected.version(),
                "line", expected.source().buggyLine(),
                "fixIndex", expected.correctFix()))).andExpect(status().isOk()).andReturn());
        assertThat(res.path("solved").asBoolean()).isTrue();
        assertThat(res.path("rewardPoints").asInt()).isEqualTo(120);
        // +120 AP Bug Hunter + 25 AP insigna BUG_HUNTER
        assertThat(points(user)).isEqualTo(before + 120 + 25);

        // A doua trimitere in aceeasi zi este refuzata.
        mvc.perform(postJson("/api/skills/bug-hunter/submit", user, Map.of(
                "challengeId", expected.source().id(),
                "version", expected.version(),
                "line", expected.source().buggyLine(),
                "fixIndex", expected.correctFix()))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_ANSWERED"));

        // Ziua urmatoare: doar remedierea corecta pe alta linie acorda recompensa partiala (40 AP).
        advanceDays(1);
        var nextDay = skillBank.bugFor(user.id(), clock.instant().atZone(java.time.ZoneId.of("Europe/Bucharest")).toLocalDate());
        int wrongLine = nextDay.source().buggyLine() == 1 ? 2 : 1;
        mvc.perform(postJson("/api/skills/bug-hunter/submit", user, Map.of(
                "challengeId", nextDay.source().id(),
                "version", nextDay.version(),
                "line", wrongLine,
                "fixIndex", nextDay.correctFix())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.solved").value(false))
                .andExpect(jsonPath("$.rewardPoints").value(40));

        // Conturile neconfirmate nu pot trimite la Bug Hunter sau module.
        TestUser unverified = registerUnverified(uniqueEmail(), "Neconfirmat Skill", null);
        mvc.perform(postJson("/api/skills/bug-hunter/submit", unverified, Map.of("line", 1, "fixIndex", 0)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("EMAIL_UNVERIFIED"));

        JsonNode exported = readJson(mvc.perform(getAs("/api/user/export", user)).andExpect(status().isOk()).andReturn());
        assertThat(exported.path("bug_hunter_attempts")).hasSize(2);
    }
}
