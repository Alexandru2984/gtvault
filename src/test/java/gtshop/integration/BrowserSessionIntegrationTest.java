package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import gtshop.config.AppProperties;
import gtshop.security.SessionCookies;
import gtshop.support.AbstractIntegrationTest;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockCookie;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;

class BrowserSessionIntegrationTest extends AbstractIntegrationTest {
    record Csrf(Cookie cookie, String token) {}
    record Browser(TestUser account, Cookie cookie, String id) {}

    private Cookie cookie(MvcResult result, String name) {
        return result.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream().map(MockCookie::parse)
                .filter(c -> c.getName().equals(name)).findFirst().orElseThrow();
    }

    private Csrf csrf() throws Exception {
        var result = mvc.perform(get("/api/auth/csrf").header("X-Session-Transport", "cookie"))
                .andExpect(status().isOk()).andReturn();
        return new Csrf(cookie(result, "rh-csrf"), readJson(result).path("token").asText());
    }

    private Browser browser() throws Exception {
        TestUser account = register();
        Csrf csrf = csrf();
        var result = mvc.perform(post("/api/auth/login").header("X-Session-Transport", "cookie")
                .header("X-XSRF-TOKEN", csrf.token()).cookie(csrf.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", account.email(), "password", "Parola-Sigura-123"))))
                .andExpect(status().isOk()).andReturn();
        JsonNode body = readJson(result);
        assertThat(body.has("token")).isFalse();
        assertThat(body.path("sessionId").asText()).isNotBlank();
        return new Browser(account, cookie(result, "rh-session"), body.path("sessionId").asText());
    }

    @Test
    void cookieLoginRequiresCsrfAndBootstrapNeverExposesTheCredential() throws Exception {
        TestUser account = register();
        mvc.perform(post("/api/auth/login").header("X-Session-Transport", "cookie").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", account.email(), "password", "Parola-Sigura-123"))))
                .andExpect(status().isForbidden()).andExpect(r -> assertThat(readJson(r).path("error").asText()).isEqualTo("CSRF_INVALID"));
        Browser browser = browser();
        assertThat(browser.cookie().isHttpOnly()).isTrue();
        var result = mvc.perform(get("/api/auth/session").cookie(browser.cookie())).andExpect(status().isOk()).andReturn();
        JsonNode body = readJson(result);
        assertThat(body.path("authenticated").asBoolean()).isTrue();
        assertThat(body.at("/user/id").asText()).isEqualTo(browser.account().id());
        assertThat(body.path("sessionId").asText()).isEqualTo(browser.id());
        assertThat(result.getResponse().getContentAsString()).doesNotContain(browser.cookie().getValue());
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    @Test
    void csrfProtectsImplicitCookieRequestsAndValidLogoutClearsTheCookie() throws Exception {
        Browser browser = browser();
        mvc.perform(post("/api/auth/logout").cookie(browser.cookie()).header("X-Session-ID", browser.id()))
                .andExpect(status().isForbidden());
        Csrf csrf = csrf();
        mvc.perform(post("/api/auth/logout").cookie(browser.cookie(), csrf.cookie()).header("X-Session-ID", browser.id())
                .header("X-XSRF-TOKEN", "wrong-token")).andExpect(status().isForbidden());
        mvc.perform(getAs("/api/user/me", browser.account())).andExpect(status().isOk());
        var logout = mvc.perform(post("/api/auth/logout").cookie(browser.cookie(), csrf.cookie())
                .header("X-Session-ID", browser.id()).header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isOk()).andReturn();
        assertThat(cookie(logout, "rh-session").getMaxAge()).isZero();
        var current = mvc.perform(get("/api/auth/session").cookie(browser.cookie())).andExpect(status().isOk()).andReturn();
        assertThat(readJson(current).path("authenticated").asBoolean()).isFalse();
        assertThat(current.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    @Test
    void staleOrMissingSessionIdentityCannotReadOrModifyTheNewAccount() throws Exception {
        Browser a = browser(), b = browser();
        Csrf csrf = csrf();
        for (String expected : new String[] {a.id(), ""}) {
            var read = mvc.perform(get("/api/user/me").cookie(b.cookie()).header("X-Session-ID", expected))
                    .andExpect(status().isConflict()).andReturn();
            assertThat(readJson(read).path("error").asText()).isEqualTo("SESSION_CHANGED");
            assertThat(read.getResponse().getContentAsString()).doesNotContain(b.account().email());
            mvc.perform(post("/api/user/profile").cookie(b.cookie(), csrf.cookie()).header("X-Session-ID", expected)
                    .header("X-XSRF-TOKEN", csrf.token()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Wrong account\"}"))
                    .andExpect(status().isConflict());
        }
        assertThat(jdbc.queryForObject("SELECT name FROM users WHERE id = ?", String.class, b.account().id())).isEqualTo("Tester Activ");
    }

    @Test
    void bearerModeNeverUsesAnAmbientCookieAndCannotExportItsCredential() throws Exception {
        Browser browser = browser();
        mvc.perform(get("/api/user/me").cookie(browser.cookie()).header("X-Session-Transport", "bearer"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/user/me").cookie(browser.cookie()).header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/logout-all").cookie(browser.cookie()).header("X-Session-Transport", "bearer"))
                .andExpect(status().isUnauthorized());
        TestUser other = register();
        var result = mvc.perform(getAs("/api/user/me", other).cookie(browser.cookie())).andExpect(status().isOk()).andReturn();
        assertThat(readJson(result).path("id").asText()).isEqualTo(other.id());
    }

    @Test
    void rotationInCookieModeDoesNotReturnABearerAndRevokesTheOldCookie() throws Exception {
        Browser browser = browser();
        Csrf csrf = csrf();
        var result = mvc.perform(post("/api/auth/logout-all").cookie(browser.cookie(), csrf.cookie())
                .header("X-Session-ID", browser.id()).header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isOk()).andReturn();
        assertThat(readJson(result).has("token")).isFalse();
        assertThat(readJson(result).path("sessionId").asText()).isNotEqualTo(browser.id());
        mvc.perform(get("/api/user/me").cookie(browser.cookie()).header("X-Session-ID", browser.id()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void staleBrowserClientsMustReloadBeforeTheyCanUseOrCreateJavascriptCredentials() throws Exception {
        TestUser user = register();
        var result = mvc.perform(getAs("/api/user/me", user).header("Sec-Fetch-Mode", "cors"))
                .andExpect(status().is(426)).andReturn();
        assertThat(readJson(result).path("error").asText()).isEqualTo("CLIENT_UPDATE_REQUIRED");
        mvc.perform(post("/api/auth/login").header("Sec-Fetch-Mode", "cors")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", user.email(), "password", "Parola-Sigura-123"))))
                .andExpect(status().is(426));
        for (String mode : new String[] {"no-cors", "navigate", "nested-navigate"}) {
            mvc.perform(post("/api/auth/logout").header("Sec-Fetch-Mode", mode))
                    .andExpect(status().is(426))
                    .andExpect(r -> assertThat(readJson(r).path("error").asText()).isEqualTo("CLIENT_UPDATE_REQUIRED"));
        }
        mvc.perform(getAs("/api/user/me", user).header("Sec-Fetch-Mode", "cors").header("X-Session-Transport", "bearer"))
                .andExpect(status().isOk());
    }

    @Test
    void normalAuthenticatedRequestsDoNotClearCsrfBetweenConsecutiveWrites() throws Exception {
        Browser browser = browser();
        Csrf csrf = csrf();
        for (String endpoint : new String[] {"/api/wishlist/rew-templatecv", "/api/user/saving-goal"}) {
            var result = mvc.perform(put(endpoint).cookie(browser.cookie(), csrf.cookie())
                    .header("X-Session-ID", browser.id()).header("X-XSRF-TOKEN", csrf.token())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"rewardId\":\"rew-templatecv\"}"))
                    .andExpect(status().isOk()).andReturn();
            assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        }
    }

    @Test
    void productionCookieIsHostOnlySecureHttpOnlyStrictAndExpires() {
        SessionCookies secure = new SessionCookies(new AppProperties());
        var response = new MockHttpServletResponse();
        secure.issue(new MockHttpServletRequest(), response, "synthetic-session-value", Instant.now().plusSeconds(3600));
        String header = response.getHeaders(HttpHeaders.SET_COOKIE).stream().filter(c -> c.startsWith("__Host-rh-session=")).findFirst().orElseThrow();
        assertThat(header).contains("Path=/", "Secure", "HttpOnly", "SameSite=Strict", "Max-Age=").doesNotContain("Domain=");
    }
}
