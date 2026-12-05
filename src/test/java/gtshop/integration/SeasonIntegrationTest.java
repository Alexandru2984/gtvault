package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import gtshop.service.SeasonService;
import gtshop.support.AbstractIntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Sezoanele folosesc luni din 2031, separate de activitatea celorlalte teste (care pornesc din
 * noiembrie 2026 si folosesc aceeasi baza de date). Fiecare inchidere proceseaza toate lunile
 * anterioare, deci testele ruleaza in ordinea lunilor folosite.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SeasonIntegrationTest extends AbstractIntegrationTest {
    @Autowired
    SeasonService seasons;

    private void earn(TestUser user, String type, int amount, String isoInstant) {
        jdbc.update("""
                INSERT INTO point_transactions (id, user_id, type, amount, balance_after, created_at, description)
                VALUES (?, ?, ?, ?, 0, ?, 'test sezon')
                """, "tx-" + UUID.randomUUID(), user.id(), type, amount, Timestamp.from(Instant.parse(isoInstant)));
    }

    private int txCount(TestUser user, String type) {
        Integer n = jdbc.queryForObject("select count(*) from point_transactions where user_id = ? and type = ?",
                Integer.class, user.id(), type);
        return n == null ? 0 : n;
    }

    @Test
    @Order(1)
    void closingAMonthRanksMonthlyXpPaysPrizesOnceAndPublishesTheArchive() throws Exception {
        TestUser gold = register();
        TestUser silver = register();
        TestUser bronze = register();
        TestUser lowXp = register();
        TestUser banned = register();
        TestUser admin = register();
        TestUser lucky = register();
        TestUser unverified = register();
        jdbc.update("UPDATE users SET email_verified_at = NULL WHERE id = ?", unverified.id());
        // Martie 2031 in Europe/Bucharest: 2031-02-28T22:00Z .. 2031-03-31T21:00Z (ora de vara din 30 martie).
        earn(gold, "QUIZ_REWARD", 900, "2031-03-10T10:00:00Z");
        earn(gold, "DAILY_STREAK", 100, "2031-02-28T22:30:00Z"); // 1 martie 00:30 ora locala: intra
        earn(silver, "QUEST_REWARD", 600, "2031-03-05T10:00:00Z");
        earn(silver, "WORDLE_REWARD", 400, "2031-03-20T10:00:00Z"); // egal cu gold, dar a ajuns mai tarziu
        earn(bronze, "QUIZ_REWARD", 700, "2031-03-12T10:00:00Z");
        earn(bronze, "QUIZ_REWARD", 5_000, "2031-03-31T21:15:00Z"); // 1 aprilie 00:15 ora locala (UTC+3)
        earn(bronze, "QUIZ_REWARD", 5_000, "2031-02-28T21:30:00Z"); // 28 februarie 23:30 locala
        earn(lowXp, "QUIZ_REWARD", SeasonService.MIN_XP - 1, "2031-03-15T10:00:00Z");
        earn(banned, "QUIZ_REWARD", 9_000, "2031-03-15T10:00:00Z");
        earn(admin, "QUIZ_REWARD", 9_000, "2031-03-15T10:00:00Z");
        earn(unverified, "QUIZ_REWARD", 12_000, "2031-03-15T10:00:00Z");
        earn(lucky, "LUCKY_WHEEL_WIN", 9_000, "2031-03-15T10:00:00Z"); // norocul nu este XP
        jdbc.update("update users set banned = true where id = ?", banned.id());
        jdbc.update("update users set role = 'ADMIN' where id = ?", admin.id());

        clock.set(Instant.parse("2031-03-30T20:00:00Z"));
        seasons.closeFinished();
        assertThat(jdbc.queryForObject("select count(*) from leaderboard_seasons where id = '2031-03'", Integer.class)).isZero();

        int goldBefore = points(gold);
        int goldXpBefore = xp(gold);
        clock.set(Instant.parse("2031-03-31T21:30:00Z")); // 1 aprilie 00:30 ora Romaniei
        seasons.closeFinished();
        assertThat(seasons.closeFinished()).isZero();

        List<String> ranked = jdbc.queryForList(
                "select user_id from season_results where season_id = '2031-03' order by rank", String.class);
        assertThat(ranked).containsExactly(gold.id(), silver.id(), bronze.id());
        assertThat(jdbc.queryForObject("select xp from season_results where season_id = '2031-03' and user_id = ?",
                Long.class, bronze.id())).isEqualTo(700L);
        assertThat(points(gold)).isEqualTo(goldBefore + SeasonService.PRIZES.get(0));
        assertThat(xp(gold)).isEqualTo(goldXpBefore);
        assertThat(txCount(gold, "SEASON_PRIZE")).isEqualTo(1);
        assertThat(txCount(lowXp, "SEASON_PRIZE")).isZero();
        assertThat(txCount(unverified, "SEASON_PRIZE")).isZero();
        assertThat(jdbc.queryForObject("select count(*) from notifications where user_id = ? and type = 'SEASON'",
                Integer.class, silver.id())).isEqualTo(1);
        // Participanti: toti cei activi si eligibili, nu doar cei premiati.
        assertThat(jdbc.queryForObject("select participants from leaderboard_seasons where id = '2031-03'", Integer.class))
                .isEqualTo(4);

        JsonNode overview = readJson(mvc.perform(getAs("/api/leaderboard/seasons", null)).andExpect(status().isOk()).andReturn());
        assertThat(overview.at("/current/id").asText()).isEqualTo("2031-04");
        assertThat(overview.at("/current/label").asText()).isEqualTo("Aprilie 2031");
        assertThat(overview.at("/current/prizePool").asInt()).isEqualTo(1_700);
        assertThat(overview.at("/past/0/id").asText()).isEqualTo("2031-03");
        assertThat(overview.at("/past/0/label").asText()).isEqualTo("Martie 2031");
        assertThat(overview.at("/past/0/podium")).hasSize(3);
        assertThat(overview.at("/past/0/podium/0/id").asText()).isEqualTo(gold.id());
        assertThat(overview.toString()).doesNotContain(gold.email()).doesNotContain("password");
        assertThat(overview.has("mine")).isFalse();

        JsonNode mine = readJson(mvc.perform(getAs("/api/leaderboard/seasons", silver)).andReturn());
        assertThat(mine.at("/mine/0/seasonId").asText()).isEqualTo("2031-03");
        assertThat(mine.at("/mine/0/rank").asInt()).isEqualTo(2);
        assertThat(mine.at("/mine/0/prize").asInt()).isEqualTo(SeasonService.PRIZES.get(1));

        mvc.perform(getAs("/api/leaderboard/seasons/2031-03", null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.standings.length()").value(3))
                .andExpect(jsonPath("$.standings[2].xp").value(700))
                .andExpect(jsonPath("$.participants").value(4));
        mvc.perform(getAs("/api/leaderboard/seasons/2031-13", null)).andExpect(status().isBadRequest());
        mvc.perform(getAs("/api/leaderboard/seasons/x'or'1'='1", null)).andExpect(status().isBadRequest());
        mvc.perform(getAs("/api/leaderboard/seasons/2031-04", null)).andExpect(status().isNotFound());

        // Podiumul apare pe profilul public; profilul privat nu il expune altor vizitatori.
        jdbc.update("update users set public_profile = true where id = ?", bronze.id());
        mvc.perform(getAs("/api/users/" + bronze.id(), null)).andExpect(jsonPath("$.seasons[0].rank").value(3))
                .andExpect(jsonPath("$.seasons[0].label").value("Martie 2031"));
        jdbc.update("update users set public_profile = false where id = ?", bronze.id());
        mvc.perform(getAs("/api/users/" + bronze.id(), null)).andExpect(jsonPath("$.seasons").doesNotExist());

        // Un cont suspendat dupa inchidere dispare din arhiva publica.
        jdbc.update("update users set banned = true where id = ?", silver.id());
        mvc.perform(getAs("/api/leaderboard/seasons/2031-03", null)).andExpect(jsonPath("$.standings.length()").value(2));
    }

    @Test
    @Order(2)
    void concurrentClosingPaysEachPrizeExactlyOnce() throws Exception {
        TestUser winner = register();
        earn(winner, "QUIZ_REWARD", 2_000, "2031-06-10T10:00:00Z");
        clock.set(Instant.parse("2031-07-01T08:00:00Z"));
        int before = points(winner);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                calls.add(() -> seasons.closeFinished());
            }
            for (Future<Integer> f : pool.invokeAll(calls)) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(txCount(winner, "SEASON_PRIZE")).isEqualTo(1);
        assertThat(points(winner)).isEqualTo(before + SeasonService.PRIZES.get(0));
        assertThat(jdbc.queryForObject("select count(*) from season_results where season_id = '2031-06'", Integer.class))
                .isEqualTo(1);
    }
}
