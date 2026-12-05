package gtshop.service;

import gtshop.config.AppProperties;
import gtshop.repository.UserRepository;
import gtshop.security.SecretBox;
import gtshop.util.InputSanitizer;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Coada durabila contine numai destinatari/linkuri criptate; rezolvarea contului este asincrona. */
@Service
public class IdentityMailStore {
    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final WalletService wallet;
    private final SecretBox secrets;
    private final ObjectMapper json;
    private final String baseUrl;
    private final byte[] rateKey;

    public IdentityMailStore(JdbcTemplate jdbc, UserRepository users, WalletService wallet, SecretBox secrets,
                            ObjectMapper json, AppProperties props, @Value("${jwt.secret}") String jwtSecret) {
        this.jdbc=jdbc; this.users=users; this.wallet=wallet; this.secrets=secrets; this.json=json;
        this.baseUrl=props.getPublicBaseUrl();
        this.rateKey=(props.getMfaSecret().isBlank()?jwtSecret:props.getMfaSecret()).getBytes(StandardCharsets.UTF_8);
        var uri=java.net.URI.create(baseUrl);
        if (!"https".equals(uri.getScheme()) || uri.getRawQuery()!=null || uri.getRawFragment()!=null || uri.getUserInfo()!=null) {
            throw new IllegalStateException("PUBLIC_BASE_URL trebuie sa fie o origine HTTPS fixa.");
        }
    }

    private String emailKey(String email) {
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(rateKey,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(("rewardhub-identity-email|"+email).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException ex) { throw new IllegalStateException("Email rate key unavailable"); }
    }

    @Transactional
    public boolean claimSignup(String email,boolean referral) {
        String column=referral?"referral_granted_at":"welcome_granted_at";
        return jdbc.update("INSERT INTO auth_signup_claims(email_hash,"+column+") VALUES (?,now()) "
                +"ON CONFLICT(email_hash) DO UPDATE SET "+column+"=now() WHERE auth_signup_claims."+column
                +" IS NULL OR auth_signup_claims."+column+"<now()-interval '90 days'",emailKey(email))>0;
    }

    @Transactional
    public void eraseRecipient(String email,boolean hadSignupBonus,boolean hadReferral) {
        if(hadSignupBonus) claimSignup(email,false);
        if(hadReferral) claimSignup(email,true);
        jdbc.update("DELETE FROM auth_email_jobs WHERE email_hash=?",emailKey(email));
        jdbc.update("DELETE FROM auth_email_limits WHERE email_hash=?",emailKey(email));
    }

    @Transactional
    public void request(String rawEmail, String purpose) {
        if (!purpose.equals("VERIFY") && !purpose.equals("RESET")) throw new IllegalArgumentException("Invalid mail purpose");
        String email=InputSanitizer.normalizeEmail(rawEmail), key=emailKey(email);
        // Aceeasi cale pentru adrese cunoscute/necunoscute; fara lookup de cont in cererea HTTP.
        jdbc.execute("SELECT pg_advisory_xact_lock(72516101)");
        if (jdbc.queryForObject("SELECT count(*) FROM auth_email_jobs",Integer.class)>=500) return;
        if (jdbc.queryForObject("SELECT count(*) FROM auth_email_limits",Integer.class)>=20_000
                && jdbc.queryForObject("SELECT count(*) FROM auth_email_limits WHERE email_hash=? AND purpose=?",Integer.class,key,purpose)==0) return;
        int accepted=jdbc.update("""
                INSERT INTO auth_email_limits(email_hash,purpose) VALUES (?,?)
                ON CONFLICT(email_hash,purpose) DO UPDATE SET
                requests=CASE WHEN auth_email_limits.window_started_at <= now()-interval '1 hour' THEN 1 ELSE auth_email_limits.requests+1 END,
                window_started_at=CASE WHEN auth_email_limits.window_started_at <= now()-interval '1 hour' THEN now() ELSE auth_email_limits.window_started_at END,
                last_requested_at=now()
                WHERE auth_email_limits.last_requested_at <= now()-interval '60 seconds'
                AND (auth_email_limits.requests<3 OR auth_email_limits.window_started_at <= now()-interval '1 hour')
                """,key,purpose);
        if (accepted!=0) enqueue(email,purpose,key);
    }

    @Transactional
    public void passwordChanged(String email) {
        // Notificarea nu contine parola, token sau link de autentificare.
        jdbc.execute("SELECT pg_advisory_xact_lock(72516101)");
        enqueue(email,"NOTICE",emailKey(email));
    }

    private void enqueue(String email,String purpose,String key) {
        String id=UUID.randomUUID().toString();
        byte[] payload=json.writeValueAsBytes(Map.of("email",email));
        jdbc.update("""
                INSERT INTO auth_email_jobs(id,purpose,email_hash,sealed_payload,expires_at)
                VALUES (?,?,?,?,?) ON CONFLICT(purpose,email_hash) DO NOTHING
                """,id,purpose,key,secrets.seal(payload,"identity-mail:"+id),Timestamp.from(Instant.now().plus(ttl(purpose))));
    }

    private static Duration ttl(String purpose) { return purpose.equals("RESET")?Duration.ofMinutes(30):Duration.ofHours(24); }

    @Transactional
    public String claim() {
        var ids=jdbc.queryForList("""
                UPDATE auth_email_jobs SET next_attempt_at=now()+interval '30 seconds'
                WHERE id=(SELECT id FROM auth_email_jobs WHERE next_attempt_at<=now() AND expires_at>now() AND attempts<6
                ORDER BY created_at,id FOR UPDATE SKIP LOCKED LIMIT 1) RETURNING id
                """,String.class);
        return ids.isEmpty()?null:ids.getFirst();
    }

    @Transactional
    public Optional<IdentityMailTransport.Message> prepare(String id) {
        var initial=jdbc.queryForList("SELECT sealed_payload FROM auth_email_jobs WHERE id=?",String.class,id);
        if (initial.isEmpty()) return Optional.empty();
        var payload=json.readTree(secrets.open(initial.getFirst(),"identity-mail:"+id));
        String email=payload.path("email").asText();
        var found=users.findByEmail(email).orElse(null);
        if (found==null) { jdbc.update("DELETE FROM auth_email_jobs WHERE id=?",id); return Optional.empty(); }
        // Ordinea este cont -> job -> token; claim() a eliberat deja blocarea jobului.
        var user=wallet.lockForAdmin(found.getId());
        var jobs=jdbc.queryForList("SELECT purpose,token_hash,expires_at,sealed_payload FROM auth_email_jobs WHERE id=? FOR UPDATE",id);
        if (jobs.isEmpty()) return Optional.empty();
        var job=jobs.getFirst();
        String purpose=(String)job.get("purpose");
        if (user.isBanned() || !email.equals(user.getEmail()) || ((Timestamp)job.get("expires_at")).toInstant().isBefore(Instant.now())
                || (purpose.equals("VERIFY") && user.isEmailVerified())) {
            jdbc.update("DELETE FROM auth_email_jobs WHERE id=?",id); return Optional.empty();
        }
        if (purpose.equals("NOTICE")) {
            jdbc.update("UPDATE auth_email_jobs SET user_id=? WHERE id=?",user.getId(),id);
            return Optional.of(new IdentityMailTransport.Message(id,purpose,email,null));
        }
        String token;
        if (job.get("token_hash")==null) {
            token=IdentityTokens.create();
            jdbc.update("DELETE FROM auth_email_tokens WHERE user_id=? AND purpose=?",user.getId(),purpose);
            jdbc.update("INSERT INTO auth_email_tokens(token_hash,user_id,purpose,email_snapshot,token_version,expires_at) VALUES (?,?,?,?,?,?)",
                    IdentityTokens.hash(token),user.getId(),purpose,email,user.getTokenVersion(),job.get("expires_at"));
            jdbc.update("UPDATE auth_email_jobs SET user_id=?,token_hash=?,sealed_payload=? WHERE id=?",user.getId(),IdentityTokens.hash(token),
                    secrets.seal(json.writeValueAsBytes(Map.of("email",email,"token",token)),"identity-mail:"+id),id);
        } else {
            payload=json.readTree(secrets.open((String)job.get("sealed_payload"),"identity-mail:"+id));
            token=payload.path("token").asText();
        }
        String path=purpose.equals("VERIFY")?"/confirma-email":"/reseteaza-parola";
        return Optional.of(new IdentityMailTransport.Message(id,purpose,email,baseUrl+path+"#token="+token));
    }

    @Transactional
    public void complete(String id, boolean success) {
        if (success) jdbc.update("DELETE FROM auth_email_jobs WHERE id=?",id);
        else {
            if(jdbc.update("DELETE FROM auth_email_jobs WHERE id=? AND attempts>=5",id)>0) return;
            jdbc.update("""
                UPDATE auth_email_jobs SET attempts=attempts+1,
                next_attempt_at=now()+make_interval(secs=>least(900,30*power(2,attempts)::int)) WHERE id=? AND attempts<6
                """,id);
        }
    }

    @Transactional
    public void cleanup() {
        jdbc.update("DELETE FROM auth_email_jobs WHERE expires_at<=now() OR attempts>=6");
        jdbc.update("DELETE FROM auth_email_tokens WHERE expires_at<=now()");
        jdbc.update("DELETE FROM auth_email_limits WHERE last_requested_at<now()-interval '1 day'");
        jdbc.update("DELETE FROM auth_signup_claims WHERE greatest(welcome_granted_at,referral_granted_at)<now()-interval '90 days'");
    }
}
