package gtshop.util;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gtshop.web.ApiException;
import org.junit.jupiter.api.Test;

class PasswordPolicyTest {
    private static void rejected(String password, String email, String name) {
        assertThatThrownBy(() -> PasswordPolicy.validate(password, email, name)).isInstanceOf(ApiException.class);
    }

    @Test
    void rejectsCommonPasswordsAndTheirDecoratedForms() {
        rejected("password", "ana@rewardhub.test", "Ana");
        rejected("Password123!", "ana@rewardhub.test", "Ana");
        rejected("!!Parola2026", "ana@rewardhub.test", "Ana");
        rejected("QWERTYUIOP", "ana@rewardhub.test", "Ana");
        rejected("1q2w3e4r", "ana@rewardhub.test", "Ana");
        rejected("teiubesc!", "ana@rewardhub.test", "Ana");
    }

    @Test
    void rejectsShortRepetitiveSequentialAndOverlongPasswords() {
        rejected("Ab1!", "ana@rewardhub.test", "Ana");
        rejected("aaaaaaaaaa", "ana@rewardhub.test", "Ana");
        rejected("abcdefgh", "ana@rewardhub.test", "Ana");
        rejected("98765432", "ana@rewardhub.test", "Ana");
        rejected("ă".repeat(37), "ana@rewardhub.test", "Ana");
    }

    @Test
    void rejectsPasswordsThatContainTheEmailOrName() {
        rejected("Florentina#2026", "florentina.pop@rewardhub.test", "Ana");
        rejected("xx-ionpopescu-77", "ion@rewardhub.test", "Ion Popescu");
        rejected("Popescu&Fiii1", "ion@rewardhub.test", "Ion Popescu");
        rejected("Constantinescu1!", "ion.constantinescu+shop@rewardhub.test", "Ion");
    }

    @Test
    void acceptsVariedPassphrases() {
        assertThatCode(() -> PasswordPolicy.validate("Parola-Sigura-123", "u123@rewardhub.test", "Tester Activ"))
                .doesNotThrowAnyException();
        assertThatCode(() -> PasswordPolicy.validate("cal verde sare gardul", "ana@rewardhub.test", "Ana"))
                .doesNotThrowAnyException();
        // Numele scurte nu blocheaza parole care le contin intamplator.
        assertThatCode(() -> PasswordPolicy.validate("banana-split-42", "ana@rewardhub.test", "Ana"))
                .doesNotThrowAnyException();
    }
}
