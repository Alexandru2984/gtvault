package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import gtshop.support.AbstractIntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class LoginProtectionIntegrationTest extends AbstractIntegrationTest {

    private ResultActions login(String email, String password, String ip) throws Exception {
        return mvc.perform(post("/api/auth/login").header("X-Real-IP", ip).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email, "password", password))));
    }

    @Test
    void repeatedFailuresFromOneSourceLockOnlyThatSourceForTheAccount() throws Exception {
        TestUser user = register();
        for (int i = 0; i < 5; i++) {
            login(user.email(), "gresita-gresita", "198.51.100.10").andExpect(status().isUnauthorized());
        }
        // Parola corecta nu mai este verificata din sursa blocata.
        login(user.email(), "Parola-Sigura-123", "198.51.100.10")
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.error").value("LOGIN_THROTTLED"));
        // Variantele de scriere ale aceluiasi email impart contorul.
        login(" " + user.email().toUpperCase() + " ", "Parola-Sigura-123", "198.51.100.10")
                .andExpect(status().isTooManyRequests());
        // Caracterele de control ASCII si spatiile Unicode nu pot ocoli limitarea per cont.
        login("\u0001\u0007" + user.email() + "\u001b\u00a0", "Parola-Sigura-123", "198.51.100.10")
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.error").value("LOGIN_THROTTLED"));
        // Aceeasi retea IPv6 /64 este tratata ca o singura sursa.
        for (int i = 0; i < 5; i++) {
            login(user.email(), "gresita-gresita", "2001:db8:aa:1::" + (i + 1)).andExpect(status().isUnauthorized());
        }
        login(user.email(), "Parola-Sigura-123", "2001:db8:aa:1::99").andExpect(status().isTooManyRequests());
        // Alta sursa si alte conturi din sursa blocata functioneaza normal.
        login(user.email(), "Parola-Sigura-123", "203.0.113.20").andExpect(status().isOk());
        TestUser other = register();
        login(other.email(), "Parola-Sigura-123", "198.51.100.10").andExpect(status().isOk());
    }

    @Test
    void distributedFailuresHitThePerAccountCeilingAndUnknownEmailsBehaveTheSame() throws Exception {
        TestUser user = register();
        String unknown = uniqueEmail();
        for (int source = 0; source < 6; source++) {
            for (int i = 0; i < 5; i++) {
                login(user.email(), "gresita-gresita", "198.51.100." + (30 + source)).andExpect(status().isUnauthorized());
                login(unknown, "gresita-gresita", "198.51.100." + (30 + source)).andExpect(status().isUnauthorized());
            }
        }
        var known = (tools.jackson.databind.node.ObjectNode) readJson(login(user.email(), "Parola-Sigura-123", "203.0.113.50")
                .andExpect(status().isTooManyRequests()).andReturn());
        var missing = (tools.jackson.databind.node.ObjectNode) readJson(login(unknown, "Parola-Sigura-123", "203.0.113.50")
                .andExpect(status().isTooManyRequests()).andReturn());
        known.remove("timestamp");
        missing.remove("timestamp");
        assertThat(missing).isEqualTo(known);
    }

    @Test
    void successfulLoginClearsTheSourceCounter() throws Exception {
        TestUser user = register();
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 4; i++) {
                login(user.email(), "gresita-gresita", "198.51.100.70").andExpect(status().isUnauthorized());
            }
            login(user.email(), "Parola-Sigura-123", "198.51.100.70").andExpect(status().isOk());
            rateLimiter.reset();
        }
    }

    @Test
    void commonPasswordsAreRejectedAtRegistrationAndPasswordChange() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", uniqueEmail(), "password", "Password123!", "name", "Ana"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("WEAK_PASSWORD"));
        rateLimiter.reset();
        TestUser user = register();
        mvc.perform(postJson("/api/auth/password", user,
                        Map.of("currentPassword", "Parola-Sigura-123", "newPassword", "qwerty2026")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("WEAK_PASSWORD"));
        String local = user.email().substring(0, user.email().indexOf('@'));
        mvc.perform(postJson("/api/auth/password", user,
                        Map.of("currentPassword", "Parola-Sigura-123", "newPassword", "Nou-" + local + "-9")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("WEAK_PASSWORD"));
    }

    @Test
    void controlCharacterPrefixesCannotBypassDistributedAccountThrottle() throws Exception {
        TestUser user = register();
        for (int source = 0; source < 6; source++) {
            for (int i = 0; i < 5; i++) {
                char ctrl = (char) (1 + ((source + i) % 8));
                login(ctrl + user.email() + "\u001b", "gresita-gresita", "198.51.100." + (100 + source))
                        .andExpect(status().isUnauthorized());
            }
        }
        login(user.email(), "Parola-Sigura-123", "203.0.113.99")
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.error").value("LOGIN_THROTTLED"));
    }

    @Test
    void legacyVoucherQueryStringVerificationIsGone() throws Exception {
        mvc.perform(getAs("/api/vouchers/verify?code=GT-AAAA-BBBB-CCCC", null)).andExpect(status().isUnauthorized());
        mvc.perform(postJson("/api/vouchers/verify", null, Map.of("code", "GT-AAAA-BBBB-CCCC"))).andExpect(status().isNotFound());
    }
}
