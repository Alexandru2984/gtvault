package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import gtshop.support.AbstractIntegrationTest;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;

/** Contractele consumate de interfață și de documentația API trebuie păstrate la schimbarea platformei. */
@SpringBootTest(classes = gtshop.GtShopApplication.class,
        properties = {"springdoc.api-docs.enabled=true", "springdoc.swagger-ui.enabled=true"})
class PlatformCompatibilityIntegrationTest extends AbstractIntegrationTest {
    @Test
    void authenticationKeepsIsoDatesNumericBalancesAndOmittedOptionalFields() throws Exception {
        TestUser user = register(uniqueEmail(), "Țară Tech", null);
        var result = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", user.email(), "password", "Parola-Sigura-123"))))
                .andExpect(status().isOk()).andReturn();
        var body = readJson(result);
        assertThat(body.size()).isEqualTo(5);
        assertThat(body.path("success").asBoolean()).isTrue();
        assertThat(Instant.parse(body.path("expiresAt").asText())).isAfter(Instant.now());
        assertThat(body.path("token").asText()).isNotBlank();
        assertThat(body.has("mfaRequired") || body.has("challenge") || body.has("sessionId")).isFalse();
        var profile = body.path("user");
        assertThat(profile.path("id").asText()).isEqualTo(user.id());
        assertThat(profile.path("name").asText()).isEqualTo("Țară Tech");
        assertThat(profile.path("activityPoints").isIntegralNumber()).isTrue();
        assertThat(profile.path("publicProfile").isBoolean()).isTrue();
        Instant createdAt = jdbc.queryForObject("SELECT created_at FROM users WHERE id = ?",
                (rs, row) -> rs.getTimestamp(1).toInstant(), user.id());
        assertThat(Instant.parse(profile.path("createdAt").asText())).isEqualTo(createdAt);
        assertThat(profile.has("passwordHash") || profile.has("tokenVersion")).isFalse();
    }

    @Test
    void enabledOpenapiGeneratesJsonAndSwaggerConfiguration() throws Exception {
        var result = mvc.perform(get("/api-docs")).andExpect(status().isOk()).andReturn();
        var document = readJson(result);
        assertThat(document.path("openapi").asText()).startsWith("3.");
        assertThat(document.path("paths").has("/api/auth/login")).isTrue();
        assertThat(document.path("paths").has("/api/rewards")).isTrue();
        assertThat(document.path("components").path("schemas").has("AuthResponse")).isTrue();
        var config = mvc.perform(get("/api-docs/swagger-config")).andExpect(status().isOk()).andReturn();
        assertThat(readJson(config).path("url").asText()).endsWith("/api-docs");
    }
}
