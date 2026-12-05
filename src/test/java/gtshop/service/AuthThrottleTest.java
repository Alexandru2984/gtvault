package gtshop.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import gtshop.model.UserProfile;
import gtshop.repository.UserRepository;
import gtshop.security.LoginThrottle;
import gtshop.security.MfaChallenges;
import gtshop.web.ApiException;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class AuthThrottleTest {
    @Test
    void queuedPasswordAndMfaRequestsRecheckTheAccountLimitAfterLocking() {
        for (boolean mfaStep : new boolean[] {false, true}) {
            UserRepository users = mock(UserRepository.class);
            PasswordEncoder passwords = mock(PasswordEncoder.class);
            WalletService wallet = mock(WalletService.class);
            SessionService sessions = mock(SessionService.class);
            MfaService mfa = mock(MfaService.class);
            LoginThrottle throttle = new LoginThrottle();
            MfaChallenges challenges = new MfaChallenges(Clock.systemUTC());
            UserProfile user = new UserProfile();
            user.setId("user-throttle");
            user.setEmail("queued@rewardhub.test");
            user.setPassword("synthetic-password-hash");
            when(users.findByEmail(user.getEmail())).thenReturn(Optional.of(user));
            when(wallet.lockForAdmin(user.getId())).thenAnswer(invocation -> {
                // Simulează eșecurile confirmate cât cererea aștepta SELECT ... FOR UPDATE.
                for (int i = 0; i < 30; i++) throttle.failure(user.getEmail(), "198.51.100." + i);
                return user;
            });
            AuthService auth = new AuthService(users, passwords, sessions, wallet, throttle, mfa, challenges,
                    mock(IdentityMailStore.class),mock(org.springframework.jdbc.core.JdbcTemplate.class));
            String challenge = challenges.create(user.getId(), 0, user.getEmail()).orElseThrow();

            assertThatThrownBy(() -> {
                if (mfaStep) auth.verifyMfa(challenge, "123456", "browser", "203.0.113.1");
                else auth.login(user.getEmail(), "synthetic-password", "browser", "203.0.113.1");
            }).isInstanceOfSatisfying(ApiException.class,
                    error -> org.assertj.core.api.Assertions.assertThat(error.getCode()).isEqualTo("LOGIN_THROTTLED"));
            verify(passwords, never()).matches(anyString(), anyString());
            verify(mfa, never()).consume(org.mockito.ArgumentMatchers.any(), anyString());
            verify(sessions, never()).issue(org.mockito.ArgumentMatchers.any(), anyString());
            verify(sessions, never()).issue(org.mockito.ArgumentMatchers.any(), anyString(), org.mockito.ArgumentMatchers.anyBoolean());
        }
    }
}
