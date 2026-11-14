package gtshop.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gtshop.config.AppProperties;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class TotpTest {
    private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void matchesTheRfc6238Sha1Vectors() {
        // RFC 6238, anexa B: ultimele 6 cifre din valorile de 8 cifre.
        assertThat(Totp.code(RFC_SECRET, Totp.step(59))).isEqualTo("287082");
        assertThat(Totp.code(RFC_SECRET, Totp.step(1_111_111_109))).isEqualTo("081804");
        assertThat(Totp.code(RFC_SECRET, Totp.step(1_234_567_890))).isEqualTo("005924");
        assertThat(Totp.code(RFC_SECRET, Totp.step(2_000_000_000))).isEqualTo("279037");
    }

    @Test
    void acceptsOneStepOfDriftAndRejectsReplays() {
        long t = 1_234_567_890;
        String current = Totp.code(RFC_SECRET, Totp.step(t));
        assertThat(Totp.match(RFC_SECRET, current, t + 30, 0)).isEqualTo(Totp.step(t));
        assertThat(Totp.match(RFC_SECRET, current, t - 30, 0)).isEqualTo(Totp.step(t));
        assertThat(Totp.match(RFC_SECRET, current, t + 60, 0)).isEqualTo(-1);
        assertThat(Totp.match(RFC_SECRET, current, t, Totp.step(t))).isEqualTo(-1);
        assertThat(Totp.match(RFC_SECRET, "12345", t, 0)).isEqualTo(-1);
        assertThat(Totp.match(RFC_SECRET, "12a456", t, 0)).isEqualTo(-1);
        assertThat(Totp.match(RFC_SECRET, null, t, 0)).isEqualTo(-1);
    }

    @Test
    void base32RoundTripsAndMatchesRfc4648() {
        assertThat(Totp.base32("foobar".getBytes(StandardCharsets.US_ASCII))).isEqualTo("MZXW6YTBOI");
        assertThat(Totp.base32(RFC_SECRET)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        byte[] secret = Totp.newSecret();
        assertThat(Totp.fromBase32(Totp.base32(secret).toLowerCase())).isEqualTo(secret);
        assertThatThrownBy(() -> Totp.fromBase32("ABC1")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sealedSecretsAreBoundToTheirAccountAndKey() {
        AppProperties props = new AppProperties();
        SecretBox box = new SecretBox(props, "a".repeat(16) + "b".repeat(16) + "c".repeat(8));
        String sealed = box.seal(RFC_SECRET, "user_mfa:user-1");
        assertThat(sealed).startsWith("v1:").doesNotContain("MTIz");
        assertThat(box.open(sealed, "user_mfa:user-1")).isEqualTo(RFC_SECRET);
        assertThat(box.seal(RFC_SECRET, "user_mfa:user-1")).isNotEqualTo(sealed);
        assertThatThrownBy(() -> box.open(sealed, "user_mfa:user-2")).isInstanceOf(IllegalStateException.class);

        props.setMfaSecret("o-cheie-separata-pentru-secretele-2fa-123");
        SecretBox rotated = new SecretBox(props, "a".repeat(16) + "b".repeat(16) + "c".repeat(8));
        assertThatThrownBy(() -> rotated.open(sealed, "user_mfa:user-1")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new SecretBox(new AppProperties(), "scurt")).isInstanceOf(IllegalStateException.class);
    }
}
