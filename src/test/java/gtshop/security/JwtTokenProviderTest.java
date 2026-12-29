package gtshop.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JwtTokenProviderTest {
    private static final String SECRET = "0123456789abcdef0123456789abcdef-jwt-unit-secret";
    private JwtTokenProvider provider;
    private SecretKey key;

    @BeforeEach
    void setUp() {
        provider = new JwtTokenProvider(SECRET, 3_600_000L, "rewardhub");
        provider.init();
        key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void acceptsStandardSignedJwsAndRejectsCompressedOrJwePayloads() {
        JwtTokenProvider.IssuedToken issued = provider.generateToken("user-123", 4);
        assertThat(provider.parse(issued.token()))
                .contains(new JwtTokenProvider.TokenClaims("user-123", 4, issued.id()));

        // JWE cu 5 segmente este respins inainte de intrarea in DefaultJwtParser.
        assertThat(provider.parse("a.b.c.d.e")).isEmpty();

        // Chiar si un JWS semnat valid cu HMAC este respins daca declara compresie DEF sau GZIP.
        Instant now = Instant.now();
        String compressedDef = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .issuer("rewardhub")
                .subject("user-123")
                .claim("tv", 4)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(600)))
                .compressWith(Jwts.ZIP.DEF)
                .signWith(key)
                .compact();
        assertThat(provider.parse(compressedDef)).isEmpty();

        String compressedGzip = Jwts.builder()
                .id(UUID.randomUUID().toString())
                .issuer("rewardhub")
                .subject("user-123")
                .claim("tv", 4)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(600)))
                .compressWith(Jwts.ZIP.GZIP)
                .signWith(key)
                .compact();
        assertThat(provider.parse(compressedGzip)).isEmpty();
    }
}
