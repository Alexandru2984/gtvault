package gtshop.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import gtshop.service.IdentityMailStore;
import gtshop.service.IdentityTokens;
import gtshop.security.Totp;
import gtshop.support.AbstractIntegrationTest;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class EmailIdentityIntegrationTest extends AbstractIntegrationTest {
    @Autowired IdentityMailStore mailStore;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    private TestUser unverified() throws Exception { return registerUnverified(uniqueEmail(),"Email Tester",null); }
    private String deliver(TestUser user,String purpose) {
        for(int i=0;i<100 && mailbox.token(user.email(),purpose)==null;i++) if(!identityDelivery.deliverOne()) break;
        String token=mailbox.token(user.email(),purpose);
        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        return token;
    }
    private String resetToken(TestUser user) throws Exception {
        mvc.perform(postJson("/api/auth/password/forgot",null,Map.of("email",user.email()))).andExpect(status().isOk());
        return deliver(user,"RESET");
    }

    @Test void unverifiedAccountsCannotClaimOrSpendPointsButCanManageTheirAccount() throws Exception {
        TestUser user=unverified();
        assertThat(points(user)).isZero();
        setPoints(user,2500); // inclusiv solduri existente/migrate
        for(String path:new String[]{"/api/gamification/daily-claim","/api/checkout","/api/cart/items"}) {
            mvc.perform(postJson(path,user,Map.of())).andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("EMAIL_UNVERIFIED"));
        }
        mvc.perform(getAs("/api/user/me",user)).andExpect(status().isOk()).andExpect(jsonPath("$.emailVerified").value(false));
        mvc.perform(postJson("/api/user/profile",user,Map.of("name","Still My Account"))).andExpect(status().isOk());
        jdbc.update("INSERT INTO notifications (id, user_id, type, title, created_at) VALUES (?, ?, 'SYSTEM', 'Alerta', now())",
                "ntf-unv-" + user.id(), user.id());
        mvc.perform(postJson("/api/notifications/read-all",user,null)).andExpect(status().isOk());
        // Comenzile fizice vechi (dinaintea V16) pot fi anulate chiar înainte de confirmarea emailului, fara cheltuirea AP.
        String oldOrder = "ORD-OLD" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        jdbc.update("INSERT INTO orders (id, user_id, status, subtotal, total, requires_shipping, created_at, updated_at) VALUES (?, ?, 'PLACED', 200, 200, true, now(), now())",
                oldOrder, user.id());
        jdbc.update("INSERT INTO purchase_records (id, order_id, user_id, reward_id, reward_name, quantity, unit_price, points_spent, status, purchase_date, fulfillment) VALUES (?, ?, ?, 'rew-sticker', 'Sticker', 1, 200, 200, 'PLACED', now(), 'PHYSICAL')",
                "pur-old-" + user.id(), oldOrder, user.id());
        mvc.perform(postJson("/api/orders/" + oldOrder + "/cancel",user,null)).andExpect(status().isOk());
        assertThat(points(user)).isEqualTo(2700);
        // Semicolon-urile sunt respinse de firewall (400), iar rutele cu AP raman blocate (403).
        mvc.perform(postJson("/api/gamification;x=1/daily-claim",user,Map.of())).andExpect(status().isBadRequest());
        mvc.perform(postJson("/api/gamification/daily-claim",user,Map.of())).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("EMAIL_UNVERIFIED"));
        user=verifyEmail(user);
        assertThat(points(user)).isEqualTo(3700);
        mvc.perform(postJson("/api/gamification/daily-claim",user,null)).andExpect(status().isOk());
    }

    @Test void tokenAndRecipientAreEncryptedInTheQueueAndConfirmationIsSingleUse() throws Exception {
        TestUser user=unverified();
        String id=mailStore.claim();
        var message=mailStore.prepare(id).orElseThrow();
        String token=java.net.URI.create(message.link).getRawFragment().substring(6);
        var row=jdbc.queryForMap("SELECT sealed_payload,token_hash,email_hash FROM auth_email_jobs WHERE id=?",id);
        assertThat(row.toString()).doesNotContain(token,user.email());
        assertThat(row.get("token_hash")).isEqualTo(IdentityTokens.hash(token));
        assertThat(message.toString()).doesNotContain(token,user.email());
        mvc.perform(postJson("/api/auth/email/verify",null,Map.of("token",token,"password","Parola-Sigura-123"))).andExpect(status().isOk());
        mvc.perform(postJson("/api/auth/email/verify",null,Map.of("token",token,"password","Parola-Sigura-123"))).andExpect(status().isBadRequest());
        assertThat(points(user)).isEqualTo(1000);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_email_tokens WHERE user_id=?",Integer.class,user.id())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_email_jobs WHERE id=?",Integer.class,id)).isZero();
    }

    @Test void expiredAndWrongPurposeLinksCannotVerifyOrReset() throws Exception {
        TestUser user=unverified();
        String token=deliver(user,"VERIFY");
        mvc.perform(postJson("/api/auth/password/reset",null,Map.of("token",token,"password","Parola-Noua-456")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("EMAIL_LINK_INVALID"));
        jdbc.update("UPDATE auth_email_tokens SET expires_at=now()-interval '1 second' WHERE user_id=?",user.id());
        mvc.perform(postJson("/api/auth/email/verify",null,Map.of("token",token,"password","Parola-Sigura-123"))).andExpect(status().isBadRequest());
        mvc.perform(postJson("/api/auth/email/verify",null,Map.of("token",IdentityTokens.create(),"password","Parola-Sigura-123"))).andExpect(status().isBadRequest());
        assertThat(points(user)).isZero();
    }

    @Test void concurrentConfirmationsGrantExactlyOneWelcomeBonus() throws Exception {
        TestUser user=unverified();
        String token=deliver(user,"VERIFY");
        try(var executor=Executors.newFixedThreadPool(2)) {
            CountDownLatch start=new CountDownLatch(1);
            var first=executor.submit(()->{start.await();return mvc.perform(postJson("/api/auth/email/verify",null,Map.of("token",token,"password","Parola-Sigura-123"))).andReturn().getResponse().getStatus();});
            var second=executor.submit(()->{start.await();return mvc.perform(postJson("/api/auth/email/verify",null,Map.of("token",token,"password","Parola-Sigura-123"))).andReturn().getResponse().getStatus();});
            start.countDown();
            assertThat(java.util.List.of(first.get(15,TimeUnit.SECONDS),second.get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,400);
        }
        assertThat(points(user)).isEqualTo(1000);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM point_transactions WHERE user_id=? AND type='WELCOME_BONUS'",Integer.class,user.id())).isEqualTo(1);
    }

    @Test void aVerificationLinkAloneCannotActivateAPrecreatedAccountAndOldSessionsAreRevoked() throws Exception {
        TestUser user=unverified();
        String token=deliver(user,"VERIFY");
        mvc.perform(postJson("/api/auth/email/verify",null,Map.of("token",token))).andExpect(status().isBadRequest());
        mvc.perform(postJson("/api/auth/email/verify",null,Map.of("token",token,"password","Parola-Noua-456")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("VERIFICATION_PASSWORD_INVALID"));
        assertThat(points(user)).isZero();
        mvc.perform(getAs("/api/user/me",user)).andExpect(status().isOk()).andExpect(jsonPath("$.emailVerified").value(false));
        mvc.perform(postJson("/api/auth/email/verify",null,Map.of("token",token,"password","Parola-Sigura-123"))).andExpect(status().isOk());
        mvc.perform(getAs("/api/user/me",user)).andExpect(status().isUnauthorized());
        assertThat(points(user)).isEqualTo(1000);
    }

    @Test void concurrentPasswordResetsConsumeTheLinkOnce() throws Exception {
        TestUser user=register();
        String token=resetToken(user);
        try(var executor=Executors.newFixedThreadPool(2)) {
            CountDownLatch start=new CountDownLatch(1);
            var first=executor.submit(()->{start.await();return mvc.perform(postJson("/api/auth/password/reset",null,
                    Map.of("token",token,"password","Parola-Noua-456"))).andReturn().getResponse().getStatus();});
            var second=executor.submit(()->{start.await();return mvc.perform(postJson("/api/auth/password/reset",null,
                    Map.of("token",token,"password","Parola-Noua-456"))).andReturn().getResponse().getStatus();});
            start.countDown();
            assertThat(java.util.List.of(first.get(15,TimeUnit.SECONDS),second.get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,400);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_sessions WHERE user_id=?",Integer.class,user.id())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_email_jobs WHERE user_id IS NULL AND purpose='NOTICE'",Integer.class)).isGreaterThanOrEqualTo(1);
    }

    @Test void referralsWaitForBothEmailOwnersInEitherConfirmationOrder() throws Exception {
        TestUser referrer=unverified();
        TestUser invited=registerUnverified(uniqueEmail(),"Invited Tester",referrer.referralCode());
        verifyEmail(invited);
        assertThat(points(invited)).isEqualTo(1000);
        assertThat(points(referrer)).isZero();
        verifyEmail(referrer);
        assertThat(points(invited)).isEqualTo(1200);
        assertThat(points(referrer)).isEqualTo(1375);
        TestUser next=registerUnverified(uniqueEmail(),"Another Tester",referrer.referralCode());
        assertThat(points(referrer)).isEqualTo(1375);
        verifyEmail(next);
        assertThat(points(next)).isEqualTo(1200);
        assertThat(points(referrer)).isEqualTo(1675);
    }

    @Test void forgotResponseDoesNotRevealMembershipAndDoesNotMutateSessionsOrPasswords() throws Exception {
        TestUser user=register();
        var known=mvc.perform(postJson("/api/auth/password/forgot",null,Map.of("email",user.email()))).andExpect(status().isOk()).andReturn();
        var unknown=mvc.perform(postJson("/api/auth/password/forgot",null,Map.of("email",uniqueEmail()))).andExpect(status().isOk()).andReturn();
        assertThat(readJson(known)).isEqualTo(readJson(unknown));
        // Ambele cereri au aceeasi structura de job criptat; lookup-ul se face numai la livrare.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_email_jobs WHERE purpose='RESET' AND user_id IS NULL",Integer.class)).isGreaterThanOrEqualTo(2);
        mvc.perform(getAs("/api/user/me",user)).andExpect(status().isOk());
        mvc.perform(postJson("/api/auth/login",null,Map.of("email",user.email(),"password","Parola-Sigura-123"))).andExpect(status().isOk());
        deliver(user,"RESET");
    }

    @Test void resetIsSingleUseRevokesAllSessionsAndRequiresNormalLogin() throws Exception {
        TestUser user=register();
        mvc.perform(postJson("/api/auth/login",null,Map.of("email",user.email(),"password","Parola-Sigura-123"))).andExpect(status().isOk());
        String token=resetToken(user);
        var result=mvc.perform(postJson("/api/auth/password/reset",null,Map.of("token",token,"password","Parola-Noua-456")))
                .andExpect(status().isOk()).andReturn();
        assertThat(readJson(result).has("token")).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_sessions WHERE user_id=?",Integer.class,user.id())).isZero();
        mvc.perform(getAs("/api/user/me",user)).andExpect(status().isUnauthorized());
        mvc.perform(postJson("/api/auth/password/reset",null,Map.of("token",token,"password","Parola-Sigura-123"))).andExpect(status().isBadRequest());
        mvc.perform(postJson("/api/auth/login",null,Map.of("email",user.email(),"password","Parola-Sigura-123"))).andExpect(status().isUnauthorized());
        mvc.perform(postJson("/api/auth/login",null,Map.of("email",user.email(),"password","Parola-Noua-456"))).andExpect(status().isOk());
        while(identityDelivery.deliverOne()) {}
        assertThat(mailbox.count(user.email(),"NOTICE")).isEqualTo(1);
    }

    @Test void passwordRecoveryPreservesMfaAndRecoveryCodes() throws Exception {
        TestUser user=register();
        var setup=readJson(mvc.perform(postJson("/api/auth/mfa/setup",user,Map.of("password","Parola-Sigura-123"))).andExpect(status().isOk()).andReturn());
        String code=Totp.code(Totp.fromBase32(setup.path("secret").asText()),Totp.step(clock.instant().getEpochSecond()));
        mvc.perform(postJson("/api/auth/mfa/enable",user,Map.of("code",code))).andExpect(status().isOk());
        int codes=jdbc.queryForObject("SELECT count(*) FROM user_mfa_recovery_codes WHERE user_id=?",Integer.class,user.id());
        String token=resetToken(user);
        mvc.perform(postJson("/api/auth/password/reset",null,Map.of("token",token,"password","Parola-Noua-456"))).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_mfa_recovery_codes WHERE user_id=?",Integer.class,user.id())).isEqualTo(codes);
        mvc.perform(postJson("/api/auth/login",null,Map.of("email",user.email(),"password","Parola-Noua-456")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mfaRequired").value(true)).andExpect(jsonPath("$.token").doesNotExist());
    }

    @Test void passwordChangeAndBanInvalidateOutstandingResetLinks() throws Exception {
        TestUser user=register();
        String token=resetToken(user);
        mvc.perform(postJson("/api/auth/password",user,Map.of("currentPassword","Parola-Sigura-123","newPassword","Parola-Noua-456"))).andExpect(status().isOk());
        mvc.perform(postJson("/api/auth/password/reset",null,Map.of("token",token,"password","Parola-Sigura-123"))).andExpect(status().isBadRequest());
        TestUser banned=register();
        String bannedToken=resetToken(banned);
        jdbc.update("UPDATE users SET banned=true WHERE id=?",banned.id());
        mvc.perform(postJson("/api/auth/password/reset",null,Map.of("token",bannedToken,"password","Parola-Noua-456"))).andExpect(status().isBadRequest());
    }

    @Test void deletingAndRecreatingAnAddressCannotRepeatSignupOrReferralBonuses() throws Exception {
        TestUser referrer=register();
        TestUser user=register(uniqueEmail(),"Invited Tester",referrer.referralCode());
        int before=points(referrer);
        mvc.perform(postJson("/api/auth/password/forgot",null,Map.of("email",user.email()))).andExpect(status().isOk());
        mvc.perform(postJson("/api/user/account/delete",user,Map.of("password","Parola-Sigura-123","confirmation","STERGE"))).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_email_tokens WHERE user_id=?",Integer.class,user.id())).isZero();
        TestUser replacement=register(user.email(),"Recreated Tester",referrer.referralCode());
        assertThat(points(replacement)).isZero();
        assertThat(points(referrer)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT state FROM signup_referral_rewards WHERE invitee_id=?",String.class,replacement.id())).isEqualTo("DUPLICATE");
    }

    @Test void providerFailureIsRetriedWithTheSameTokenAndIdempotencyKey() throws Exception {
        TestUser user=unverified();
        mailbox.fail=true;
        try { while(identityDelivery.deliverOne()) {} } finally { mailbox.fail=false; }
        var row=jdbc.queryForMap("SELECT id,token_hash,attempts FROM auth_email_jobs WHERE user_id=? AND purpose='VERIFY'",user.id());
        assertThat(((Number)row.get("attempts")).intValue()).isEqualTo(1);
        jdbc.update("UPDATE auth_email_jobs SET next_attempt_at=now() WHERE id=?",row.get("id"));
        String token=deliver(user,"VERIFY");
        assertThat(IdentityTokens.hash(token)).isEqualTo(row.get("token_hash"));
        verifyEmail(user);
        assertThat(points(user)).isEqualTo(1000);
    }

    @Test void repeatedEmailRequestsAreSilentlyLimitedWithoutRotatingAnAlreadySentToken() throws Exception {
        TestUser user=register();
        String token=resetToken(user);
        for(int i=0;i<3;i++) mvc.perform(postJson("/api/auth/password/forgot",null,Map.of("email",user.email()))).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT token_hash FROM auth_email_tokens WHERE user_id=? AND purpose='RESET'",String.class,user.id())).isEqualTo(IdentityTokens.hash(token));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_email_jobs WHERE user_id=? AND purpose='RESET'",Integer.class,user.id())).isZero();
    }

    @Test void aFullQueueCannotGrowWhenUnknownAddressesRequestEmails() {
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(status->{
            jdbc.update("""
                    INSERT INTO auth_email_jobs(id,purpose,email_hash,sealed_payload,expires_at)
                    SELECT 'capacity-'||i,'VERIFY',md5(i::text)||md5(i::text),'synthetic capacity fixture',now()+interval '1 hour'
                    FROM generate_series(1,500-(SELECT count(*)::int FROM auth_email_jobs)) i
                    """);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_email_jobs",Integer.class)).isEqualTo(500);
            mailStore.request(uniqueEmail(),"RESET");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_email_jobs",Integer.class)).isEqualTo(500);
            status.setRollbackOnly();
        });
    }
}
