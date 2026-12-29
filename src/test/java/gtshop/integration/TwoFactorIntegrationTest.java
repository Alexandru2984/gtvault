package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import gtshop.security.Totp;
import gtshop.support.AbstractIntegrationTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class TwoFactorIntegrationTest extends AbstractIntegrationTest {
    private static final String PASSWORD = "Parola-Sigura-123";

    private record Enrolled(TestUser user, String secret, List<String> recoveryCodes) {}

    private String code(String secret) {
        return Totp.code(Totp.fromBase32(secret), Totp.step(clock.instant().getEpochSecond()));
    }

    private Enrolled enroll(TestUser user) throws Exception {
        JsonNode setup = readJson(mvc.perform(postJson("/api/auth/mfa/setup", user, Map.of("password", PASSWORD)))
                .andExpect(status().isOk()).andReturn());
        String secret = setup.path("secret").asText();
        JsonNode enabled = readJson(mvc.perform(postJson("/api/auth/mfa/enable", user, Map.of("code", code(secret))))
                .andExpect(status().isOk()).andReturn());
        List<String> codes = new ArrayList<>();
        enabled.path("recoveryCodes").forEach(c -> codes.add(c.asText()));
        clock.advance(Duration.ofSeconds(30));
        return new Enrolled(user, secret, codes);
    }

    private JsonNode login(String email) throws Exception {
        return readJson(mvc.perform(postJson("/api/auth/login", null, Map.of("email", email, "password", PASSWORD)))
                .andExpect(status().isOk()).andReturn());
    }

    private TestUser verified(TestUser user, String challenge, String code) throws Exception {
        JsonNode res = readJson(mvc.perform(postJson("/api/auth/mfa/verify", null, Map.of("challenge", challenge, "code", code)))
                .andExpect(status().isOk()).andReturn());
        return new TestUser(user.id(), user.email(), res.path("token").asText(), user.referralCode());
    }

    @Test
    void enrollmentStoresAnEncryptedSecretAndClosesOtherSessions() throws Exception {
        TestUser user = register();
        JsonNode second = login(user.email());
        TestUser otherSession = new TestUser(user.id(), user.email(), second.path("token").asText(), user.referralCode());

        mvc.perform(getAs("/api/auth/mfa", user)).andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.requiredForAdmin").value(false));
        mvc.perform(postJson("/api/auth/mfa/setup", user, Map.of("password", "gresita-gresita")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("WRONG_PASSWORD"));

        JsonNode setup = readJson(mvc.perform(postJson("/api/auth/mfa/setup", user, Map.of("password", PASSWORD)))
                .andExpect(status().isOk()).andReturn());
        String secret = setup.path("secret").asText();
        assertThat(secret).matches("[A-Z2-7]{32}");
        assertThat(setup.path("uri").asText()).startsWith("otpauth://totp/RewardHub:")
                .contains("secret=" + secret).contains("issuer=RewardHub");
        String stored = jdbc.queryForObject("select secret_enc from user_mfa where user_id = ?", String.class, user.id());
        assertThat(stored).startsWith("v1:").doesNotContain(secret);
        mvc.perform(getAs("/api/auth/mfa", user)).andExpect(jsonPath("$.pending").value(true))
                .andExpect(jsonPath("$.enabled").value(false));

        // Un secret neconfirmat nu schimba autentificarea.
        assertThat(login(user.email()).path("token").asText()).isNotEmpty();

        mvc.perform(postJson("/api/auth/mfa/enable", user, Map.of("code", "000000")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("MFA_INVALID_CODE"));
        JsonNode enabled = readJson(mvc.perform(postJson("/api/auth/mfa/enable", user, Map.of("code", code(secret))))
                .andExpect(status().isOk()).andReturn());
        assertThat(enabled.path("recoveryCodes")).hasSize(10);
        enabled.path("recoveryCodes").forEach(c -> assertThat(c.asText()).matches("[A-Z2-9]{5}-[A-Z2-9]{5}"));
        Integer plain = jdbc.queryForObject("select count(*) from user_mfa_recovery_codes where user_id = ? and code_hash = ?",
                Integer.class, user.id(), enabled.at("/recoveryCodes/0").asText().replace("-", ""));
        assertThat(plain).isZero();

        mvc.perform(getAs("/api/user/me", otherSession)).andExpect(status().isUnauthorized());
        mvc.perform(getAs("/api/auth/mfa", user)).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.recoveryCodesLeft").value(10))
                .andExpect(jsonPath("$.sessionVerified").value(true));
        mvc.perform(postJson("/api/auth/mfa/setup", user, Map.of("password", PASSWORD)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("MFA_ALREADY_ENABLED"));

        String export = mvc.perform(getAs("/api/user/export", user)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(export).doesNotContain(secret).doesNotContain(stored);
    }

    @Test
    void loginNeedsTheSecondFactorAndCodesCannotBeReplayed() throws Exception {
        Enrolled e = enroll(register());
        JsonNode first = login(e.user().email());
        assertThat(first.path("mfaRequired").asBoolean()).isTrue();
        assertThat(first.has("token")).isFalse();
        assertThat(first.has("user")).isFalse();
        String challenge = first.path("challenge").asText();

        String now = code(e.secret());
        TestUser session = verified(e.user(), challenge, now);
        mvc.perform(getAs("/api/user/me", session)).andExpect(status().isOk());
        mvc.perform(getAs("/api/auth/mfa", session)).andExpect(jsonPath("$.sessionVerified").value(true));
        // Provocarea folosita nu mai este valabila.
        mvc.perform(postJson("/api/auth/mfa/verify", null, Map.of("challenge", challenge, "code", now)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("MFA_CHALLENGE_EXPIRED"));

        // Acelasi cod nu poate fi refolosit pe o provocare noua.
        String again = login(e.user().email()).path("challenge").asText();
        mvc.perform(postJson("/api/auth/mfa/verify", null, Map.of("challenge", again, "code", now)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("MFA_INVALID_CODE"));
        clock.advance(Duration.ofSeconds(30));
        verified(e.user(), again, code(e.secret()));
    }

    @Test
    void recoveryCodesWorkOnceAndCanBeRegenerated() throws Exception {
        Enrolled e = enroll(register());
        String recovery = e.recoveryCodes().get(3);
        TestUser session = verified(e.user(), login(e.user().email()).path("challenge").asText(),
                " " + recovery.toLowerCase() + " ");
        mvc.perform(getAs("/api/auth/mfa", session)).andExpect(jsonPath("$.recoveryCodesLeft").value(9));
        mvc.perform(postJson("/api/auth/mfa/verify", null,
                        Map.of("challenge", login(e.user().email()).path("challenge").asText(), "code", recovery)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("MFA_INVALID_CODE"));

        mvc.perform(postJson("/api/auth/mfa/recovery-codes", session, Map.of("password", PASSWORD, "code", "123")))
                .andExpect(status().isBadRequest());
        TestUser secondDevice = verified(e.user(), login(e.user().email()).path("challenge").asText(), e.recoveryCodes().get(4));
        mvc.perform(getAs("/api/user/me", secondDevice)).andExpect(status().isOk());
        JsonNode fresh = readJson(mvc.perform(postJson("/api/auth/mfa/recovery-codes", session,
                Map.of("password", PASSWORD, "code", code(e.secret())))).andExpect(status().isOk()).andReturn());
        assertThat(fresh.path("recoveryCodes")).hasSize(10);
        // Rotirea codurilor de recuperare inchide celelalte sesiuni active.
        mvc.perform(getAs("/api/user/me", secondDevice)).andExpect(status().isUnauthorized());
        mvc.perform(getAs("/api/auth/mfa", session)).andExpect(jsonPath("$.recoveryCodesLeft").value(10));
        // Codurile vechi nefolosite nu mai sunt valabile.
        mvc.perform(postJson("/api/auth/mfa/verify", null,
                        Map.of("challenge", login(e.user().email()).path("challenge").asText(), "code", e.recoveryCodes().get(0))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void challengesExpireAfterFiveMinutesOrFiveWrongCodes() throws Exception {
        Enrolled e = enroll(register());
        String challenge = login(e.user().email()).path("challenge").asText();
        for (int i = 0; i < 5; i++) {
            mvc.perform(postJson("/api/auth/mfa/verify", null, Map.of("challenge", challenge, "code", "00000" + i)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(postJson("/api/auth/mfa/verify", null, Map.of("challenge", challenge, "code", code(e.secret()))))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("MFA_CHALLENGE_EXPIRED"));

        rateLimiter.reset();
        loginThrottle.reset();
        String slow = login(e.user().email()).path("challenge").asText();
        clock.advance(Duration.ofMinutes(5));
        mvc.perform(postJson("/api/auth/mfa/verify", null, Map.of("challenge", slow, "code", code(e.secret()))))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("MFA_CHALLENGE_EXPIRED"));

        // Un logout global intre parola si cod invalideaza provocarea.
        rateLimiter.reset();
        String pending = login(e.user().email()).path("challenge").asText();
        TestUser session = verified(e.user(), login(e.user().email()).path("challenge").asText(), code(e.secret()));
        mvc.perform(postJson("/api/auth/logout-all", session, null)).andExpect(status().isOk());
        clock.advance(Duration.ofSeconds(30));
        mvc.perform(postJson("/api/auth/mfa/verify", null, Map.of("challenge", pending, "code", code(e.secret()))))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("MFA_CHALLENGE_EXPIRED"));
    }

    @Test
    void theSameCodeCannotOpenTwoSessionsConcurrently() throws Exception {
        Enrolled e = enroll(register());
        List<String> challenges = List.of(login(e.user().email()).path("challenge").asText(),
                login(e.user().email()).path("challenge").asText(), login(e.user().email()).path("challenge").asText());
        String code = code(e.secret());
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            List<Callable<Integer>> calls = challenges.stream().<Callable<Integer>>map(c -> () -> mvc.perform(
                    postJson("/api/auth/mfa/verify", null, Map.of("challenge", c, "code", code)))
                    .andReturn().getResponse().getStatus()).toList();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : pool.invokeAll(calls)) {
                statuses.add(f.get());
            }
            assertThat(statuses).containsOnlyOnce(200).filteredOn(s -> s != 200).containsOnly(400);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void administrationRequiresASessionConfirmedWithTheSecondFactor() throws Exception {
        TestUser admin = register();
        jdbc.update("update users set role = 'ADMIN' where id = ?", admin.id());
        mvc.perform(getAs("/api/admin/stats", admin)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ADMIN_MFA_REQUIRED"));
        mvc.perform(getAs("/api/auth/mfa", admin)).andExpect(jsonPath("$.requiredForAdmin").value(true));
        TestUser regular = register();
        mvc.perform(getAs("/api/admin/stats", regular)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        Enrolled e = enroll(admin);
        mvc.perform(getAs("/api/admin/stats", admin)).andExpect(status().isOk());

        TestUser fresh = verified(admin, login(admin.email()).path("challenge").asText(), code(e.secret()));
        mvc.perform(getAs("/api/admin/stats", fresh)).andExpect(status().isOk());

        // Schimbarea parolei pastreaza confirmarea sesiunii curente.
        JsonNode changed = readJson(mvc.perform(postJson("/api/auth/password", fresh,
                Map.of("currentPassword", PASSWORD, "newPassword", "Alta-Fraza-Lunga-77"))).andExpect(status().isOk()).andReturn());
        TestUser afterChange = new TestUser(admin.id(), admin.email(), changed.path("token").asText(), admin.referralCode());
        mvc.perform(getAs("/api/admin/stats", afterChange)).andExpect(status().isOk());

        clock.advance(Duration.ofSeconds(30));
        TestUser extraAdminSession = verified(admin,
                readJson(mvc.perform(postJson("/api/auth/login", null, Map.of("email", admin.email(), "password", "Alta-Fraza-Lunga-77")))
                        .andExpect(status().isOk()).andReturn()).path("challenge").asText(),
                code(e.secret()));
        mvc.perform(getAs("/api/admin/stats", extraAdminSession)).andExpect(status().isOk());
        clock.advance(Duration.ofSeconds(30));
        mvc.perform(postJson("/api/auth/mfa/disable", afterChange, Map.of("password", PASSWORD, "code", code(e.secret()))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("WRONG_PASSWORD"));
        mvc.perform(postJson("/api/auth/mfa/disable", afterChange, Map.of("password", "Alta-Fraza-Lunga-77", "code", code(e.secret()))))
                .andExpect(status().isOk());
        // Dezactivarea 2FA inchide celelalte sesiuni si elimina dreptul administrativ pe sesiunea curenta.
        mvc.perform(getAs("/api/user/me", extraAdminSession)).andExpect(status().isUnauthorized());
        mvc.perform(getAs("/api/admin/stats", afterChange)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ADMIN_MFA_REQUIRED"));
        // Fara 2FA, autentificarea emite direct tokenul, dar fara drepturi administrative.
        JsonNode direct = readJson(mvc.perform(postJson("/api/auth/login", null,
                Map.of("email", admin.email(), "password", "Alta-Fraza-Lunga-77"))).andExpect(status().isOk()).andReturn());
        assertThat(direct.path("token").asText()).isNotEmpty();
        Integer notices = jdbc.queryForObject("select count(*) from notifications where user_id = ? and type = 'SECURITY'",
                Integer.class, admin.id());
        assertThat(notices).isEqualTo(2);
    }

    @Test
    void deletingTheAccountRemovesTwoFactorData() throws Exception {
        Enrolled e = enroll(register());
        mvc.perform(postJson("/api/user/account/delete", e.user(), Map.of("password", PASSWORD, "confirmation", "STERGE")))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from user_mfa where user_id = ?", Integer.class, e.user().id())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from user_mfa_recovery_codes where user_id = ?", Integer.class,
                e.user().id())).isZero();
    }
}
