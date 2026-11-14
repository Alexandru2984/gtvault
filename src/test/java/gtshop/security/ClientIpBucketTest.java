package gtshop.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ClientIpBucketTest {
    @Test
    void ipv6AddressesShareTheirSlash64AndIpv4StaysExact() {
        String a = ClientIpResolver.bucket("2001:db8:1:2:3:4:5:6");
        assertThat(a).isEqualTo("2001:db8:1:2::/64");
        assertThat(ClientIpResolver.bucket("2001:0DB8:0001:0002:ffff::1")).isEqualTo(a);
        assertThat(ClientIpResolver.bucket("2001:db8:1:3::1")).isNotEqualTo(a);
        assertThat(ClientIpResolver.bucket("203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(ClientIpResolver.bucket("::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(ClientIpResolver.bucket(":::bad")).isEqualTo(":::bad");
        assertThat(ClientIpResolver.bucket(null)).isNull();
    }

    @Test
    void exhaustedPeeksWithoutConsumingAndForgetClearsAKey() {
        AtomicLong clock = new AtomicLong();
        RateLimiter limiter = new RateLimiter(10, clock::get);
        assertThat(limiter.isExhausted("k", 2, 60_000)).isFalse();
        limiter.tryAcquire("k", 10, 60_000);
        assertThat(limiter.isExhausted("k", 2, 60_000)).isFalse();
        limiter.tryAcquire("k", 10, 60_000);
        assertThat(limiter.isExhausted("k", 2, 60_000)).isTrue();
        assertThat(limiter.isExhausted("k", 2, 60_000)).isTrue();

        clock.addAndGet(TimeUnit.SECONDS.toNanos(61));
        assertThat(limiter.isExhausted("k", 2, 60_000)).isFalse();

        limiter.tryAcquire("k", 10, 60_000);
        limiter.tryAcquire("k", 10, 60_000);
        limiter.forget("k");
        assertThat(limiter.isExhausted("k", 1, 60_000)).isFalse();
    }
}
