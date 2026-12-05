package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import gtshop.service.GuildChallengeService;
import gtshop.service.GuildChallengeService.Kind;
import gtshop.support.AbstractIntegrationTest;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Provocarile de breasla folosesc saptamani din 2032-2034, fara activitatea celorlalte teste (care
 * pornesc din noiembrie 2026 si folosesc aceeasi baza de date). Fiecare test are saptamanile lui.
 */
class GuildChallengeIntegrationTest extends AbstractIntegrationTest {
    private static final ZoneId RO = ZoneId.of("Europe/Bucharest");

    @Autowired
    GuildChallengeService challenges;

    private static LocalDate weekWith(Kind kind, LocalDate from) {
        LocalDate week = from;
        while (GuildChallengeService.kindFor(week) != kind) {
            week = week.plusWeeks(1);
        }
        return week;
    }

    private static Instant at(LocalDate week, int dayOffset, int hour) {
        return week.plusDays(dayOffset).atTime(hour, 0).atZone(RO).toInstant();
    }

    private void earn(TestUser user, String guild, String type, int amount, Instant when) {
        jdbc.update("""
                INSERT INTO point_transactions (id, user_id, type, amount, balance_after, created_at, description, guild_id)
                VALUES (?, ?, ?, ?, 0, ?, 'test breasla', ?)
                """, "tx-" + UUID.randomUUID(), user.id(), type, amount, Timestamp.from(when), guild);
    }

    private void join(TestUser user, String guild) {
        jdbc.update("UPDATE users SET guild_id = ? WHERE id = ?", guild, user.id());
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private JsonNode overview(TestUser viewer) throws Exception {
        return readJson(mvc.perform(getAs("/api/guilds/challenges", viewer)).andExpect(status().isOk()).andReturn());
    }

    private static JsonNode guild(JsonNode overview, String id) {
        for (JsonNode g : overview.path("guilds")) {
            if (g.path("id").asText().equals(id)) {
                return g;
            }
        }
        throw new AssertionError("Breasla lipseste: " + id);
    }

    @Test
    void contributionsStayWithTheGuildOfTheMomentAndEachMemberIsPaidOnce() throws Exception {
        LocalDate week = weekWith(Kind.XP, LocalDate.of(2032, 1, 5));
        clock.set(at(week, 1, 9));
        TestUser a1 = register();
        TestUser a2 = register();
        TestUser low = register();
        TestUser switcher = register();
        TestUser p1 = register();
        TestUser banned = register();
        TestUser admin = register();
        TestUser lucky = register();
        TestUser unverified = register();
        jdbc.update("UPDATE users SET email_verified_at = NULL WHERE id = ?", unverified.id());
        join(unverified, "JAVA_KNIGHTS");
        for (TestUser u : List.of(a1, a2, low, banned, admin, lucky)) {
            join(u, "JAVA_KNIGHTS");
        }
        join(p1, "PYTHON_WIZARDS");
        join(switcher, "PYTHON_WIZARDS"); // a contribuit intai pentru Java, apoi s-a mutat

        JsonNode fresh = overview(null);
        assertThat(fresh.at("/challenge/kind").asText()).isEqualTo("XP");
        assertThat(fresh.at("/challenge/weekStart").asText()).isEqualTo(week.toString());
        assertThat(guild(fresh, "JAVA_KNIGHTS").path("target").asInt()).isEqualTo(1_000);
        assertThat(guild(fresh, "JAVA_KNIGHTS").path("goal").asText()).isEqualTo("Strângeți împreună 1.000 XP");
        assertThat(fresh.has("mine")).isFalse();

        earn(a1, "JAVA_KNIGHTS", "QUIZ_REWARD", 600, at(week, 1, 10));
        earn(a2, "JAVA_KNIGHTS", "WORDLE_REWARD", 300, at(week, 2, 10));
        earn(low, "JAVA_KNIGHTS", "DAILY_STREAK", 40, at(week, 2, 11));
        earn(switcher, "JAVA_KNIGHTS", "QUEST_REWARD", 200, at(week, 1, 12));
        earn(switcher, "PYTHON_WIZARDS", "QUIZ_REWARD", 450, at(week, 3, 12));
        earn(p1, "PYTHON_WIZARDS", "QUIZ_REWARD", 100, at(week, 3, 13));
        earn(banned, "JAVA_KNIGHTS", "QUIZ_REWARD", 5_000, at(week, 2, 9));
        earn(admin, "JAVA_KNIGHTS", "QUIZ_REWARD", 5_000, at(week, 2, 9));
        earn(unverified, "JAVA_KNIGHTS", "QUIZ_REWARD", 12_000, at(week, 2, 9));
        earn(lucky, "JAVA_KNIGHTS", "LUCKY_WHEEL_WIN", 5_000, at(week, 2, 9)); // norocul nu este XP
        earn(a1, "JAVA_KNIGHTS", "QUIZ_REWARD", 9_000, at(week, -1, 23)); // duminica dinainte: alta saptamana
        jdbc.update("UPDATE users SET banned = true WHERE id = ?", banned.id());
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", admin.id());

        clock.set(at(week, 4, 9));
        JsonNode live = overview(a1);
        JsonNode java = guild(live, "JAVA_KNIGHTS");
        assertThat(java.path("progress").asLong()).isEqualTo(1_140);
        assertThat(java.path("completed").asBoolean()).isTrue();
        assertThat(java.path("percent").asInt()).isEqualTo(100);
        assertThat(java.path("contributors").asInt()).isEqualTo(4);
        assertThat(java.path("eligibleContributors").asInt()).isEqualTo(3);
        assertThat(java.at("/topContributors/0/name").asText()).isEqualTo("Tester Activ");
        assertThat(java.at("/topContributors/0/me").asBoolean()).isTrue();
        assertThat(guild(live, "PYTHON_WIZARDS").path("percent").asInt()).isEqualTo(55);
        assertThat(live.at("/mine/guildId").asText()).isEqualTo("JAVA_KNIGHTS");
        assertThat(live.at("/mine/contribution").asLong()).isEqualTo(600);
        assertThat(live.at("/mine/rank").asInt()).isEqualTo(1);
        assertThat(live.at("/mine/eligible").asBoolean()).isTrue();
        JsonNode lowView = overview(low);
        assertThat(lowView.at("/mine/eligible").asBoolean()).isFalse();
        assertThat(lowView.at("/mine/missing").asInt()).isEqualTo(10);
        assertThat(live.toString()).doesNotContain(a1.email()).doesNotContain("password");

        earn(p1, "PYTHON_WIZARDS", "WORDLE_REWARD", 500, at(week, 6, 23)); // duminica 23:00, ultima ora
        int a1Before = points(a1);
        int a1Xp = xp(a1);
        int switcherBefore = points(switcher);

        clock.set(at(week, 6, 22));
        assertThat(challenges.closeFinished()).isZero(); // saptamana nu s-a terminat
        clock.set(at(week, 7, 1));
        assertThat(challenges.closeFinished()).isEqualTo(1);
        assertThat(challenges.closeFinished()).isZero();

        String rewards = "SELECT user_id FROM guild_challenge_rewards WHERE week_start = ? ORDER BY user_id";
        assertThat(jdbc.queryForList(rewards, String.class, Date.valueOf(week)))
                .containsExactlyInAnyOrder(a1.id(), a2.id(), switcher.id(), p1.id());
        assertThat(jdbc.queryForObject("SELECT guild_id FROM guild_challenge_rewards WHERE week_start = ? AND user_id = ?",
                String.class, Date.valueOf(week), switcher.id())).isEqualTo("PYTHON_WIZARDS");
        assertThat(points(a1)).isEqualTo(a1Before + GuildChallengeService.REWARD);
        assertThat(xp(a1)).isEqualTo(a1Xp);
        assertThat(points(switcher)).isEqualTo(switcherBefore + GuildChallengeService.REWARD);
        assertThat(count("SELECT count(*) FROM point_transactions WHERE user_id = ? AND type = 'GUILD_CHALLENGE'", switcher.id())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM point_transactions WHERE user_id = ? AND type = 'GUILD_CHALLENGE'", low.id())).isZero();
        assertThat(count("SELECT count(*) FROM notifications WHERE user_id = ? AND type = 'GUILD'", a2.id())).isEqualTo(1);
        Map<String, Object> javaRow = jdbc.queryForMap(
                "SELECT final_progress, completed, rewarded_members FROM guild_challenges WHERE week_start = ? AND guild_id = 'JAVA_KNIGHTS'",
                Date.valueOf(week));
        assertThat(((Number) javaRow.get("final_progress")).longValue()).isEqualTo(1_140);
        assertThat(javaRow.get("completed")).isEqualTo(true);
        assertThat(((Number) javaRow.get("rewarded_members")).intValue()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT completed FROM guild_challenges WHERE week_start = ? AND guild_id = 'DEVOPS_TITANS'",
                Boolean.class, Date.valueOf(week))).isFalse();

        // Saptamana urmatoare: arhiva arata rezultatul si premiul propriu, iar provocarea noua porneste de la zero.
        JsonNode next = overview(switcher);
        assertThat(next.at("/challenge/weekStart").asText()).isEqualTo(week.plusWeeks(1).toString());
        assertThat(next.at("/challenge/kind").asText()).isEqualTo(GuildChallengeService.kindFor(week.plusWeeks(1)).name());
        assertThat(next.at("/lastWeek/weekStart").asText()).isEqualTo(week.toString());
        assertThat(next.at("/lastWeek/myReward/guildId").asText()).isEqualTo("PYTHON_WIZARDS");
        assertThat(next.at("/lastWeek/myReward/prize").asInt()).isEqualTo(GuildChallengeService.REWARD);
        assertThat(guild(next, "PYTHON_WIZARDS").path("progress").asLong()).isZero();
        assertThat(readJson(mvc.perform(getAs("/api/user/export", switcher)).andReturn()).path("guild_challenge_rewards")).hasSize(1);
    }

    @Test
    void targetsScaleWithActiveMembersAndPresenceCountsDistinctDays() throws Exception {
        LocalDate week = weekWith(Kind.DAILY, LocalDate.of(2033, 1, 3));
        clock.set(at(week, -10, 12));
        List<TestUser> devops = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            TestUser u = register();
            join(u, "DEVOPS_TITANS");
            devops.add(u);
        }
        // Cinci membri activi in ultimele 4 saptamani; al saselea are doar bonusul de bun venit.
        for (int i = 0; i < 5; i++) {
            earn(devops.get(i), "DEVOPS_TITANS", "QUIZ_REWARD", 100, at(week, -10, 12));
        }
        clock.set(at(week, 0, 8));
        JsonNode fresh = overview(devops.get(0));
        JsonNode guild = guild(fresh, "DEVOPS_TITANS");
        assertThat(guild.path("activeMembers").asInt()).isEqualTo(5);
        assertThat(guild.path("target").asInt()).isEqualTo(Kind.DAILY.target(5)).isEqualTo(20);
        assertThat(guild.path("goal").asText()).isEqualTo("Adunați 20 de zile de prezență");
        assertThat(Kind.QUEST.title(10)).isEqualTo("Finalizați 10 misiuni");
        assertThat(Kind.QUIZ.title(105)).isEqualTo("Răspundeți corect la 105 quiz-uri");
        assertThat(Kind.XP.title(1_250)).isEqualTo("Strângeți împreună 1.250 XP");

        // Bonusul si pragul de streak din aceeasi zi conteaza o singura data.
        TestUser u = devops.get(0);
        earn(u, "DEVOPS_TITANS", "DAILY_STREAK", 50, at(week, 0, 9));
        earn(u, "DEVOPS_TITANS", "DAILY_STREAK", 200, at(week, 0, 9));
        earn(u, "DEVOPS_TITANS", "DAILY_STREAK", 50, at(week, 1, 0)); // marti 00:00 ora locala
        earn(u, "DEVOPS_TITANS", "QUIZ_REWARD", 100, at(week, 1, 10)); // alt tip: nu conteaza saptamana asta
        JsonNode mine = overview(u).path("mine");
        assertThat(mine.path("contribution").asLong()).isEqualTo(2);
        assertThat(mine.path("eligible").asBoolean()).isTrue();

        // Tinta creata ramane fixa chiar daca breasla castiga membri activi in timpul saptamanii.
        earn(devops.get(5), "DEVOPS_TITANS", "QUIZ_REWARD", 100, at(week, 1, 11));
        assertThat(guild(overview(null), "DEVOPS_TITANS").path("target").asInt()).isEqualTo(20);

        // Saptamana se inchide la final, ca celelalte teste sa nu gaseasca saptamani deschise.
        clock.set(at(week, 7, 1));
        challenges.closeFinished();
        assertThat(count("SELECT count(*) FROM guild_challenges WHERE week_start = ? AND closed_at IS NULL", Date.valueOf(week))).isZero();
    }

    @Test
    void concurrentClosingPaysEachMemberExactlyOnce() throws Exception {
        LocalDate week = weekWith(Kind.QUIZ, LocalDate.of(2034, 1, 2));
        clock.set(at(week, 0, 10));
        TestUser member = register();
        join(member, "FRONTEND_NINJAS");
        overview(null);
        for (int day = 0; day < 6; day++) {
            for (int i = 0; i < 2; i++) {
                earn(member, "FRONTEND_NINJAS", "QUIZ_REWARD", 100, at(week, day, 10 + i));
            }
        }
        clock.set(at(week, 7, 3));
        int before = points(member);
        // Pot exista si saptamani lasate deschise de alte teste; fiecare trebuie inchisa exact o data.
        int open = count("SELECT count(DISTINCT week_start) FROM guild_challenges WHERE closed_at IS NULL AND week_start < ?",
                Date.valueOf(week.plusWeeks(1)));
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                calls.add(() -> challenges.closeFinished());
            }
            int closed = 0;
            for (Future<Integer> f : pool.invokeAll(calls)) {
                closed += f.get();
            }
            assertThat(closed).isEqualTo(open);
        } finally {
            pool.shutdownNow();
        }
        assertThat(points(member)).isEqualTo(before + GuildChallengeService.REWARD);
        assertThat(count("SELECT count(*) FROM guild_challenge_rewards WHERE user_id = ?", member.id())).isEqualTo(1);
    }

    @Test
    void realCreditsRecordTheGuildOfTheMember() throws Exception {
        TestUser u = register();
        mvc.perform(postJson("/api/guilds/select", u, Map.of("guildId", "PYTHON_WIZARDS"))).andExpect(status().isOk());
        mvc.perform(postJson("/api/gamification/daily-claim", u, null)).andExpect(status().isOk());
        assertThat(jdbc.queryForList("SELECT DISTINCT guild_id FROM point_transactions WHERE user_id = ? AND type = 'DAILY_STREAK'",
                String.class, u.id())).containsExactly("PYTHON_WIZARDS");
        clock.advance(Duration.ofDays(8));
        mvc.perform(postJson("/api/guilds/select", u, Map.of("guildId", "DEVOPS_TITANS"))).andExpect(status().isOk());
        mvc.perform(postJson("/api/gamification/daily-claim", u, null)).andExpect(status().isOk());
        assertThat(jdbc.queryForList("SELECT guild_id FROM point_transactions WHERE user_id = ? AND type = 'DAILY_STREAK' ORDER BY created_at",
                String.class, u.id())).startsWith("PYTHON_WIZARDS").endsWith("DEVOPS_TITANS");
    }

    @Test
    void administratorsDoNotGetAPersonalContribution() throws Exception {
        TestUser admin = register();
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", admin.id());
        assertThat(overview(admin).has("mine")).isFalse();
        TestUser member = register();
        assertThat(overview(member).path("mine").path("guildId").asText()).isEqualTo("JAVA_KNIGHTS");
    }

    @Test
    void guildTopMembersHidePrivateProfilesAndIncludeMembersWithoutAGuild() throws Exception {
        TestUser u = register(uniqueEmail(), "Cavaler Discret", null);
        jdbc.update("UPDATE users SET guild_id = NULL, public_profile = false, total_points_earned = 900000000 WHERE id = ?", u.id());
        try {
            JsonNode top = readJson(mvc.perform(getAs("/api/guilds", null)).andExpect(status().isOk()).andReturn());
            JsonNode first = guild(top, "JAVA_KNIGHTS").path("topMembers").get(0);
            assertThat(first.path("name").asText()).isEqualTo("Cavaler Discret");
            assertThat(first.path("id").isNull()).isTrue();

            jdbc.update("UPDATE users SET public_profile = true WHERE id = ?", u.id());
            top = readJson(mvc.perform(getAs("/api/guilds", null)).andExpect(status().isOk()).andReturn());
            assertThat(guild(top, "JAVA_KNIGHTS").path("topMembers").get(0).path("id").asText()).isEqualTo(u.id());
        } finally {
            jdbc.update("UPDATE users SET total_points_earned = 0 WHERE id = ?", u.id());
        }
    }
}
