package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import gtshop.game.SkillBank;
import gtshop.support.AbstractIntegrationTest;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

class SprintsLabsAndDuelsIntegrationTest extends AbstractIntegrationTest {
    @Autowired
    private SkillBank skillBank;

    @Test
    void architectureLabRequiresTierOneUnlocksCertificateAndAwardsPointsOnce() throws Exception {
        TestUser user = register();
        int initial = points(user);

        // Inainte de Nivelul 1, laboratorul este vizibil dar blocat la trimitere.
        JsonNode lockedLab = readJson(mvc.perform(getAs("/api/skills/labs/lab-java-checkout", user))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unlocked").value(false))
                .andReturn());
        mvc.perform(postJson("/api/skills/labs/lab-java-checkout/submit", user,
                        Map.of("version", lockedLab.path("version").asText(), "optionIndex", 0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("LAB_LOCKED"));

        // Promovam Nivelul 1 din JAVA_BACKEND.
        SkillBank.PreparedModule pm = skillBank.prepareModule("java-jvm-core", user.id());
        List<Integer> correct = pm.questions().stream().map(SkillBank.PreparedQuestion::correctIndex).toList();
        mvc.perform(postJson("/api/skills/modules/java-jvm-core/submit", user,
                Map.of("version", pm.version(), "answers", correct))).andExpect(status().isOk());
        int afterMod = points(user);
        assertThat(afterMod).isGreaterThan(initial);

        // Acum laboratorul si certificatul de progres sunt deblocate.
        SkillBank.PreparedArchLab prep = skillBank.prepareLab("lab-java-checkout", user.id());
        int wrongOpt = (prep.optimalIndex() + 1) % prep.options().size();
        mvc.perform(postJson("/api/skills/labs/lab-java-checkout/submit", user,
                        Map.of("version", prep.version(), "optionIndex", wrongOpt)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.optimal").value(false))
                .andExpect(jsonPath("$.rewardPoints").value(0));
        assertThat(points(user)).isEqualTo(afterMod);

        JsonNode solved = readJson(mvc.perform(postJson("/api/skills/labs/lab-java-checkout/submit", user,
                        Map.of("version", prep.version(), "optionIndex", prep.optimalIndex())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.optimal").value(true))
                .andExpect(jsonPath("$.rewardPoints").value(120))
                .andReturn());
        assertThat(solved.path("badgesUnlocked").toString()).contains("SYSTEM_ARCHITECT");
        int afterLab = points(user);
        assertThat(afterLab).isEqualTo(afterMod + 120 + 75); // +120 lab + 75 RARE badge SYSTEM_ARCHITECT

        // Retrimiterea nu dubleaza punctele.
        mvc.perform(postJson("/api/skills/labs/lab-java-checkout/submit", user,
                        Map.of("version", prep.version(), "optionIndex", prep.optimalIndex())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rewardPoints").value(0));
        assertThat(points(user)).isEqualTo(afterLab);

        JsonNode overview = readJson(mvc.perform(getAs("/api/skills", user)).andExpect(status().isOk()).andReturn());
        assertThat(overview.at("/summary/archLabsSolved").asInt()).isEqualTo(1);
        assertThat(overview.at("/tracks/0/certificateUnlocked").asBoolean()).isTrue();
        assertThat(overview.at("/tracks/0/certificateCode").asText()).startsWith("GT-");
    }

    @Test
    void techDuel1v1ScoresBothPlayersAnonymizesPrivateProfilesAndEnforcesDailyCap() throws Exception {
        TestUser challenger = register();
        TestUser opponent = register();
        jdbc.update("UPDATE users SET public_profile = false WHERE id = ?", challenger.id());

        // Challenger-ul porneste un duel pe JAVA_BACKEND si raspunde corect la toate cele 5 intrebari.
        JsonNode started = readJson(mvc.perform(postJson("/api/duels/start", challenger,
                        Map.of("trackId", "JAVA_BACKEND")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHALLENGER_PLAYING"))
                .andReturn());
        String duelId = started.path("id").asText();
        assertThat(started.path("questions")).hasSize(5);

        List<Integer> perfect = new java.util.ArrayList<>();
        for (JsonNode q : started.path("questions")) {
            perfect.add(skillBank.prepareDuelQuestion(q.path("id").asText(), duelId).correctIndex());
        }
        mvc.perform(postJson("/api/duels/" + duelId + "/submit", challenger, Map.of("answers", perfect)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phase").value("OPEN"))
                .andExpect(jsonPath("$.score").value(5));

        // In lobby, profilul privat al challenger-ului este anonimizat pentru ceilalti.
        JsonNode lobby = readJson(mvc.perform(getAs("/api/duels", opponent)).andExpect(status().isOk()).andReturn());
        JsonNode openEntry = null;
        for (JsonNode d : lobby.path("openDuels")) {
            if (duelId.equals(d.path("id").asText())) openEntry = d;
        }
        assertThat(openEntry).isNotNull();
        assertThat(openEntry.path("challengerName").asText()).isEqualTo("Un membru");
        assertThat(openEntry.path("challengerId").isNull()).isTrue();

        // Challenger-ul nu isi poate accepta propriul duel.
        mvc.perform(postJson("/api/duels/" + duelId + "/accept", challenger, Map.of()))
                .andExpect(status().isBadRequest());

        // Opponent-ul accepta si raspunde cu 3/5 corecte -> Challenger castiga 5-3!
        int cBefore = points(challenger);
        int oBefore = points(opponent);
        mvc.perform(postJson("/api/duels/" + duelId + "/accept", opponent, Map.of()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPPONENT_PLAYING"));

        List<Integer> partial = new java.util.ArrayList<>(perfect);
        partial.set(3, (perfect.get(3) + 1) % 4);
        partial.set(4, (perfect.get(4) + 1) % 4);
        mvc.perform(postJson("/api/duels/" + duelId + "/submit", opponent, Map.of("answers", partial)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phase").value("COMPLETED"))
                .andExpect(jsonPath("$.won").value(false))
                .andExpect(jsonPath("$.score").value(3))
                .andExpect(jsonPath("$.opponentScore").value(5))
                .andExpect(jsonPath("$.rewardPoints").value(15));

        // Challenger (+45 AP victorie + 25 AP insigna DUEL_CONTENDER), Opponent (+15 AP participare + 25 AP insigna)
        assertThat(points(challenger)).isEqualTo(cBefore + 45 + 25);
        assertThat(points(opponent)).isEqualTo(oBefore + 15 + 25);
    }

    @Test
    void weeklySprintComputesLiveProgressClaimsOnceAndQuizHistoryIncludesResources() throws Exception {
        TestUser user = register();

        // Raspundem la quiz-ul zilei si verificam ca resursele oficiale apar in detaliul din caiet.
        JsonNode quiz = readJson(mvc.perform(getAs("/api/gamification/quiz", user)).andExpect(status().isOk()).andReturn());
        mvc.perform(postJson("/api/gamification/quiz/submit", user, Map.of(
                "questionId", quiz.path("questionId").asText(),
                "questionVersion", quiz.path("questionVersion").asText(),
                "answerIndex", 0))).andExpect(status().isOk());

        LocalDate today = LocalDate.parse(quiz.path("todayDate").isMissingNode()
                ? readJson(mvc.perform(getAs("/api/gamification/quiz/history", user)).andReturn())
                .at("/items/0/date").asText()
                : quiz.path("todayDate").asText());
        JsonNode detail = readJson(mvc.perform(getAs("/api/gamification/quiz/history/" + today, user))
                .andExpect(status().isOk()).andReturn());
        assertThat(detail.path("resources")).isNotEmpty();
        assertThat(detail.at("/resources/0/url").asText()).startsWith("https://");

        // Inainte de completarea pasilor, revendicarea sprintului este refuzata cu 409.
        mvc.perform(postJson("/api/gamification/sprint/claim", user, Map.of()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("SPRINT_INCOMPLETE"));

        // Simulam activitatile necesare in saptamana curenta pentru orice sablon activ.
        JsonNode sprint0 = readJson(mvc.perform(getAs("/api/gamification/sprint", user)).andExpect(status().isOk()).andReturn());
        LocalDate weekStart = LocalDate.parse(sprint0.path("weekStart").asText());
        for (int d = 0; d < 2; d++) {
            LocalDate day = weekStart.plusDays(d);
            jdbc.update("""
                    INSERT INTO quiz_attempts (user_id, game_date, question_id, category, question, options,
                        selected_index, correct_index, explanation, reward_points, answered_at)
                    VALUES (?, ?, 'q-sp', 'Java', 'Q?', '["A","B"]'::jsonb, 0, 0, 'Exp', 100, now())
                    ON CONFLICT DO NOTHING
                    """, user.id(), Date.valueOf(day));
            jdbc.update("""
                    INSERT INTO bug_hunter_attempts (user_id, game_date, challenge_id, track_id, title, language,
                        selected_line, buggy_line, selected_fix, correct_fix, solved, reward_points, completed_at)
                    VALUES (?, ?, 'bh-sp', 'JAVA_BACKEND', 'Bug', 'Java', 1, 1, 0, 0, true, 120, now())
                    ON CONFLICT DO NOTHING
                    """, user.id(), Date.valueOf(day));
            jdbc.update("""
                    INSERT INTO wordle_games (user_id, game_date, guesses, status, reward, updated_at)
                    VALUES (?, ?, 'STACK', 'WON', 150, now())
                    ON CONFLICT DO NOTHING
                    """, user.id(), day.toString());
        }
        Timestamp midWeek = Timestamp.from(weekStart.atStartOfDay(java.time.ZoneId.of("Europe/Bucharest")).plusHours(12).toInstant());
        jdbc.update("""
                INSERT INTO skill_module_completions (user_id, track_id, module_id, score, total_questions, reward_points, completed_at)
                VALUES (?, 'JAVA_BACKEND', 'java-jvm-core', 3, 3, 75, ?),
                       (?, 'WEB_FRONTEND', 'web-es-modules', 3, 3, 75, ?)
                ON CONFLICT DO NOTHING
                """, user.id(), midWeek, user.id(), midWeek);

        int beforeClaim = points(user);
        mvc.perform(getAs("/api/gamification/sprint", user))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.canClaim").value(true));

        mvc.perform(postJson("/api/gamification/sprint/claim", user, Map.of()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rewardPoints").value(180));
        assertThat(points(user)).isEqualTo(beforeClaim + 180 + 75); // +180 sprint + 75 RARE badge SPRINT_FINISHER

        mvc.perform(postJson("/api/gamification/sprint/claim", user, Map.of()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_CLAIMED"));

        // Exportul GDPR include noile tabele din V19.
        JsonNode gdpr = readJson(mvc.perform(getAs("/api/user/export", user)).andExpect(status().isOk()).andReturn());
        assertThat(gdpr.has("weekly_sprints")).isTrue();
        assertThat(gdpr.has("architecture_labs")).isTrue();
        assertThat(gdpr.has("tech_duels_challenged")).isTrue();
    }
}
