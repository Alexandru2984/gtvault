package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import gtshop.security.JwtTokenProvider;
import gtshop.service.SessionService;
import gtshop.support.AbstractIntegrationTest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockCookie;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(classes = gtshop.GtShopApplication.class, properties = "jwt.expiration=604800000")
class AdminSessionLimitsIntegrationTest extends AbstractIntegrationTest {
    @Autowired JwtTokenProvider tokens;

    private TestUser admin() throws Exception {
        TestUser user = register();
        promoteToAdmin(user);
        return user;
    }

    private String id(TestUser user) { return tokens.parse(user.token()).orElseThrow().sessionId(); }

    private void age(TestUser user, Duration created, Duration idle) {
        Instant now = Instant.now();
        jdbc.update("UPDATE user_sessions SET created_at = ?, last_seen_at = ? WHERE id = ?",
                Timestamp.from(now.minus(created)), Timestamp.from(now.minus(idle)), id(user));
    }

    @Test
    void freshAdministrativeLoginCapsTheTokenAndRegistryAtEightHours() throws Exception {
        TestUser admin = admin();
        var result = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", admin.email(), "password", "Parola-Sigura-123"))))
                .andExpect(status().isOk()).andReturn();
        var auth = readJson(result);
        Instant expiry = Instant.parse(auth.path("expiresAt").asText());
        assertThat(expiry).isBetween(Instant.now().plus(Duration.ofHours(8).minusMinutes(1)),
                Instant.now().plus(Duration.ofHours(8)));
        String id = tokens.parse(auth.path("token").asText()).orElseThrow().sessionId();
        Instant stored = jdbc.queryForObject("SELECT expires_at FROM user_sessions WHERE id = ?", Timestamp.class, id).toInstant();
        assertThat(Duration.between(stored, expiry).abs().toNanos()).isLessThan(1000);
    }

    @Test
    void requestWaitingForTheSessionLockMustRecheckTheRealExpirationTime() throws Exception {
        TestUser admin = admin();
        age(admin, Duration.ofMinutes(30), Duration.ofMinutes(15).minusSeconds(2));
        try (var connection = jdbc.getDataSource().getConnection(); var executor = Executors.newSingleThreadExecutor()) {
            connection.setAutoCommit(false);
            try {
                try (var statement = connection.prepareStatement("SELECT id FROM user_sessions WHERE id = ? FOR UPDATE")) {
                    statement.setString(1, id(admin));
                    try (var result = statement.executeQuery()) { assertThat(result.next()).isTrue(); }
                }
                CountDownLatch started = new CountDownLatch(1);
                var pending = executor.submit(() -> {
                    started.countDown();
                    return mvc.perform(getAs("/api/user/me", admin)).andReturn().getResponse().getStatus();
                });
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                Thread.sleep(100);
                assertThat(pending.isDone()).isFalse();
                Thread.sleep(2100);
                connection.commit();
                assertThat(pending.get(10, TimeUnit.SECONDS)).isEqualTo(401);
            } finally { connection.rollback(); }
        }
    }

    @Test
    void absoluteLimitAppliesToLegacyAdminSessionsEvenWithRecentTraffic() throws Exception {
        TestUser admin = admin(), member = register();
        age(admin, Duration.ofHours(9), Duration.ZERO);
        age(member, Duration.ofHours(9), Duration.ZERO);
        mvc.perform(getAs("/api/user/me", admin)).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_sessions WHERE id = ?", Integer.class, id(admin))).isZero();
        mvc.perform(getAs("/api/user/me", member)).andExpect(status().isOk());
    }

    @Test
    void idleAdminSessionCannotBeRevivedByAnActivityRequestOrARead() throws Exception {
        TestUser admin = admin();
        age(admin, Duration.ofMinutes(30), Duration.ofMinutes(16));
        mvc.perform(postJson("/api/auth/activity", admin, null)).andExpect(status().isUnauthorized());
        mvc.perform(getAs("/api/user/me", admin)).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_sessions WHERE id = ?", Integer.class, id(admin))).isZero();
    }

    @Test
    void backgroundPollingAndBootstrapDoNotExtendTheIdleDeadline() throws Exception {
        TestUser admin = admin();
        age(admin, Duration.ofMinutes(30), Duration.ofMinutes(10));
        Timestamp lastSeen = jdbc.queryForObject("SELECT last_seen_at FROM user_sessions WHERE id = ?", Timestamp.class, id(admin));
        for (String path : new String[] {"/api/auth/session", "/api/auth/csrf", "/api/notifications/unread-count"}) {
            var response = mvc.perform(getAs(path, admin)).andExpect(status().isOk()).andReturn();
            Instant expiry = Instant.parse(response.getResponse().getHeader(SessionService.EXPIRY_HEADER));
            assertThat(expiry).isEqualTo(lastSeen.toInstant().plus(SessionService.ADMIN_IDLE));
        }
        assertThat(jdbc.queryForObject("SELECT last_seen_at FROM user_sessions WHERE id = ?", Timestamp.class, id(admin))).isEqualTo(lastSeen);
    }

    @Test
    void realActivityExtendsIdleTimeWithoutExtendingTheAbsoluteDeadline() throws Exception {
        TestUser admin = admin();
        age(admin, Duration.ofHours(7).plusMinutes(55), Duration.ofMinutes(14));
        Instant absolute = jdbc.queryForObject("SELECT created_at FROM user_sessions WHERE id = ?", Timestamp.class, id(admin))
                .toInstant().plus(SessionService.ADMIN_ABSOLUTE);
        var response = mvc.perform(postJson("/api/auth/activity", admin, null)).andExpect(status().isOk()).andReturn();
        assertThat(Instant.parse(response.getResponse().getHeader(SessionService.EXPIRY_HEADER))).isEqualTo(absolute);
        assertThat(jdbc.queryForObject("SELECT last_seen_at FROM user_sessions WHERE id = ?", Timestamp.class, id(admin)).toInstant())
                .isAfter(Instant.now().minusSeconds(5));
    }

    @Test
    void repeatedLogoutAllCannotResetTheAbsoluteLimit() throws Exception {
        TestUser admin = admin();
        age(admin, Duration.ofHours(7).plusMinutes(50), Duration.ZERO);
        Instant absolute = jdbc.queryForObject("SELECT created_at FROM user_sessions WHERE id = ?", Timestamp.class, id(admin))
                .toInstant().plus(SessionService.ADMIN_ABSOLUTE);
        TestUser current = admin;
        for (int attempt = 0; attempt < 2; attempt++) {
            var result = mvc.perform(postJson("/api/auth/logout-all", current, null)).andExpect(status().isOk()).andReturn();
            var auth = readJson(result);
            assertThat(Instant.parse(auth.path("expiresAt").asText())).isEqualTo(absolute);
            current = new TestUser(admin.id(), admin.email(), auth.path("token").asText(), admin.referralCode());
        }
        mvc.perform(getAs("/api/user/me", admin)).andExpect(status().isUnauthorized());
        mvc.perform(getAs("/api/user/me", current)).andExpect(status().isOk());
    }

    @Test
    void passwordRotationAlsoPreservesTheAdministrativeDeadline() throws Exception {
        TestUser admin = admin();
        age(admin, Duration.ofHours(7).plusMinutes(50), Duration.ZERO);
        Instant absolute = jdbc.queryForObject("SELECT created_at FROM user_sessions WHERE id = ?", Timestamp.class, id(admin))
                .toInstant().plus(SessionService.ADMIN_ABSOLUTE);
        var result = mvc.perform(postJson("/api/auth/password", admin,
                Map.of("currentPassword", "Parola-Sigura-123", "newPassword", "Parola-Noua-456")))
                .andExpect(status().isOk()).andReturn();
        assertThat(Instant.parse(readJson(result).path("expiresAt").asText())).isEqualTo(absolute);
        mvc.perform(getAs("/api/user/me", admin)).andExpect(status().isUnauthorized());
    }

    @Test
    void listHidesIdleAdministrativeSessionsAndBootstrapReportsTheIdleDeadline() throws Exception {
        TestUser admin = admin();
        var second = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", admin.email(), "password", "Parola-Sigura-123"))))
                .andExpect(status().isOk()).andReturn();
        String secondId = tokens.parse(readJson(second).path("token").asText()).orElseThrow().sessionId();
        age(admin, Duration.ofMinutes(30), Duration.ofMinutes(16));
        var active = jdbc.queryForList("SELECT id FROM user_sessions WHERE user_id = ?", String.class, admin.id());
        assertThat(active).hasSize(2);
        var result = mvc.perform(get("/api/auth/session").header("Authorization", "Bearer " + readJson(second).path("token").asText()))
                .andExpect(status().isOk()).andReturn();
        assertThat(readJson(result).path("sessionId").asText()).isEqualTo(secondId);
        assertThat(Instant.parse(readJson(result).path("expiresAt").asText())).isBefore(Instant.now().plus(Duration.ofMinutes(16)));
        var sessions = mvc.perform(get("/api/auth/sessions").header("Authorization", "Bearer " + readJson(second).path("token").asText()))
                .andExpect(status().isOk()).andReturn();
        assertThat(readJson(sessions).path("items").size()).isEqualTo(1);
    }

    @Test
    void browserCookieRetainsTheAbsoluteExpiryWhileMetadataUsesTheIdleDeadline() throws Exception {
        TestUser admin = admin();
        var csrfResult = mvc.perform(get("/api/auth/csrf").header("X-Session-Transport", "cookie")).andReturn();
        MockCookie csrf = csrfResult.getResponse().getHeaders("Set-Cookie").stream().map(MockCookie::parse)
                .filter(c -> c.getName().equals("rh-csrf")).findFirst().orElseThrow();
        var result = mvc.perform(post("/api/auth/login").header("X-Session-Transport", "cookie").cookie(csrf)
                .header("X-XSRF-TOKEN", readJson(csrfResult).path("token").asText()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", admin.email(), "password", "Parola-Sigura-123"))))
                .andExpect(status().isOk()).andReturn();
        var session = result.getResponse().getHeaders("Set-Cookie").stream().map(MockCookie::parse)
                .filter(c -> c.getName().equals("rh-session")).findFirst().orElseThrow();
        assertThat(session.getMaxAge()).isGreaterThan(30 * 60);
        assertThat(readJson(result).has("token")).isFalse();
        assertThat(Instant.parse(readJson(result).path("expiresAt").asText())).isBetween(
                Instant.now().plus(Duration.ofMinutes(14)), Instant.now().plus(Duration.ofMinutes(16)));
    }
}
