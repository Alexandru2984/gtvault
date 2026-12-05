package gtshop.service;

import gtshop.game.Badge;
import gtshop.model.UserProfile;
import gtshop.model.TxType;
import gtshop.repository.UserRepository;
import gtshop.web.ApiException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmailIdentityService {
    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final WalletService wallet;
    private final PasswordEncoder passwords;
    private final SessionService sessions;
    private final NotificationService notifications;
    private final BadgeService badges;
    private final IdentityMailStore mail;
    private final gtshop.security.RateLimiter limiter;
    public EmailIdentityService(JdbcTemplate jdbc,UserRepository users,WalletService wallet,PasswordEncoder passwords,
                                SessionService sessions,NotificationService notifications,BadgeService badges,IdentityMailStore mail,
                                gtshop.security.RateLimiter limiter) {
        this.jdbc=jdbc; this.users=users; this.wallet=wallet; this.passwords=passwords; this.sessions=sessions;
        this.notifications=notifications; this.badges=badges; this.mail=mail;
        this.limiter=limiter;
    }

    private static ApiException invalid() { return ApiException.badRequest("EMAIL_LINK_INVALID",
            "Linkul a expirat sau nu mai este valid. Cere un link nou."); }

    private Map<String,Object> token(String raw,String purpose,boolean lock) {
        if (!IdentityTokens.validFormat(raw)) throw invalid();
        var rows=jdbc.queryForList("SELECT user_id,email_snapshot,token_version,expires_at FROM auth_email_tokens "
                +"WHERE token_hash=? AND purpose=?"+(lock?" FOR UPDATE":""),IdentityTokens.hash(raw),purpose);
        if (rows.isEmpty()) throw invalid();
        var row=rows.getFirst();
        if (!((Timestamp)row.get("expires_at")).toInstant().isAfter(Instant.now())) throw invalid();
        return row;
    }
    private void check(Map<String,Object> token,UserProfile user,boolean reset) {
        if (user.isBanned() || !user.getEmail().equals(token.get("email_snapshot"))
                || (reset && user.getTokenVersion()!=((Number)token.get("token_version")).intValue())) throw invalid();
    }

    @Transactional
    public String verify(String raw,String password) {
        String owner=(String)token(raw,"VERIFY",false).get("user_id");
        if(!limiter.tryAcquire("email-proof:"+IdentityTokens.hash(raw),5,900_000)) throw ApiException.tooManyRequests("Prea multe încercări. Încearcă mai târziu sau cere un link nou.");
        // Confirmarile serializeaza doar acordarea bonusurilor. Conturile se blocheaza apoi in ordinea ID-urilor,
        // ca transferurile AP; nu detinem un cont inainte de a decide ordinea.
        jdbc.execute("SELECT pg_advisory_xact_lock(72516102)");
        var referrals=jdbc.queryForList("""
                SELECT r.invitee_id,r.referrer_id FROM signup_referral_rewards r
                JOIN users i ON i.id=r.invitee_id JOIN users f ON f.id=r.referrer_id
                WHERE r.state='PENDING' AND NOT i.banned AND NOT f.banned
                AND ((r.invitee_id=? AND f.email_verified_at IS NOT NULL) OR
                     (r.referrer_id=? AND i.email_verified_at IS NOT NULL))
                ORDER BY r.created_at,r.invitee_id LIMIT 21
                """,owner,owner);
        TreeSet<String> ids=new TreeSet<>(); ids.add(owner);
        for (var r:referrals) { ids.add((String)r.get("invitee_id")); ids.add((String)r.get("referrer_id")); }
        Map<String,UserProfile> locked=new HashMap<>();
        for (String id:ids) locked.put(id,wallet.lockForAdmin(id));
        UserProfile user=locked.get(owner);
        check(token(raw,"VERIFY",true),user,false);
        if(!passwords.matches(password==null?"":password,user.getPassword()))
            throw ApiException.badRequest("VERIFICATION_PASSWORD_INVALID","Parola nu este corectă. Folosește parola contului pentru care ai primit mesajul.");
        if (user.isEmailVerified()) throw invalid();
        user.setEmailVerifiedAt(Instant.now());
        if (!user.isSignupBonusGranted()) {
            user.setSignupBonusGranted(true);
            if(mail.claimSignup(user.getEmail(),false))
                wallet.credit(user,AuthService.WELCOME_BONUS,TxType.WELCOME_BONUS,"Bonus de bun venit după confirmarea emailului");
        } else {
            mail.claimSignup(user.getEmail(),false);
        }
        users.saveAndFlush(user);
        for (var row:referrals) grantReferral(locked.get(row.get("invitee_id")),locked.get(row.get("referrer_id")));
        jdbc.update("DELETE FROM auth_email_tokens WHERE user_id=? AND purpose='VERIFY'",owner);
        user.setTokenVersion(user.getTokenVersion()+1);
        users.saveAndFlush(user);
        sessions.revokeAll(owner);
        return owner;
    }

    private void grantReferral(UserProfile invited,UserProfile referrer) {
        if (!invited.isEmailVerified() || !referrer.isEmailVerified() || invited.isBanned() || referrer.isBanned()) return;
        int paid=jdbc.queryForObject("SELECT count(*) FROM signup_referral_rewards WHERE referrer_id=? AND state='PAID'",Integer.class,referrer.getId());
        boolean capped=paid>=AuthService.MAX_REWARDED_REFERRALS;
        int claimed=jdbc.update("UPDATE signup_referral_rewards SET state=?,paid_at=now() WHERE invitee_id=? AND state='PENDING'",
                capped?"CAPPED":"PAID",invited.getId());
        if (claimed==0) return;
        if(!mail.claimSignup(invited.getEmail(),true)) {
            jdbc.update("UPDATE signup_referral_rewards SET state='DUPLICATE' WHERE invitee_id=?",invited.getId());
            return;
        }
        wallet.credit(invited,AuthService.REFERRAL_NEW_USER_BONUS,TxType.REFERRAL_BONUS,"Bonus invitație confirmată");
        if (!capped) {
            wallet.credit(referrer,AuthService.REFERRAL_REFERRER_BONUS,TxType.REFERRAL_BONUS,"Bonus prieten cu email confirmat");
            notifications.notify(referrer.getId(),"REFERRAL","Invitația ta a fost confirmată",
                    invited.getName()+" și-a confirmat emailul. Ai primit +300 AP.","🤝","#/profil");
            badges.evaluate(referrer,Badge.RECRUITER,Badge.INFLUENCER);
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString="${rewardhub.identity.benefits-delay-ms:60000}",
            initialDelayString="${rewardhub.identity.benefits-delay-ms:60000}")
    @Transactional
    public void settlePendingReferrals() {
        jdbc.execute("SELECT pg_advisory_xact_lock(72516102)");
        var rows=jdbc.queryForList("""
                SELECT r.invitee_id,r.referrer_id FROM signup_referral_rewards r
                JOIN users i ON i.id=r.invitee_id JOIN users f ON f.id=r.referrer_id
                WHERE r.state='PENDING' AND i.email_verified_at IS NOT NULL AND f.email_verified_at IS NOT NULL
                AND NOT i.banned AND NOT f.banned ORDER BY r.created_at,r.invitee_id LIMIT 50
                """);
        TreeSet<String> ids=new TreeSet<>();
        for(var row:rows) { ids.add((String)row.get("invitee_id")); ids.add((String)row.get("referrer_id")); }
        Map<String,UserProfile> locked=new HashMap<>();
        for(String id:ids) locked.put(id,wallet.lockForAdmin(id));
        for(var row:rows) grantReferral(locked.get(row.get("invitee_id")),locked.get(row.get("referrer_id")));
    }

    @Transactional
    public String resetPassword(String raw,String password) {
        String owner=(String)token(raw,"RESET",false).get("user_id");
        var user=wallet.lockForAdmin(owner);
        check(token(raw,"RESET",true),user,true);
        AuthService.validateNewPassword(password,user.getEmail(),user.getName());
        if (passwords.matches(password,user.getPassword())) throw ApiException.badRequest("Parola nouă trebuie să fie diferită de cea veche.");
        user.setPassword(passwords.encode(password));
        user.setTokenVersion(user.getTokenVersion()+1);
        users.saveAndFlush(user);
        sessions.revokeAll(owner);
        jdbc.update("DELETE FROM auth_email_tokens WHERE user_id=? AND purpose='RESET'",owner);
        mail.passwordChanged(user.getEmail());
        return owner;
    }
}
