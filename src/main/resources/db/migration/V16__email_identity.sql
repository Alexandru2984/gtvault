ALTER TABLE users ADD COLUMN email_verified_at timestamptz;
ALTER TABLE users ADD COLUMN signup_bonus_granted boolean NOT NULL DEFAULT false;
-- Soldurile vechi raman intacte; confirmarea nu acorda din nou bonusul deja primit.
UPDATE users SET signup_bonus_granted = true;

CREATE TABLE signup_referral_rewards (
    invitee_id varchar(64) PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    referrer_id varchar(64) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    state varchar(12) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','PAID','CAPPED','DUPLICATE')),
    created_at timestamptz NOT NULL DEFAULT now(),
    paid_at timestamptz,
    CHECK (invitee_id <> referrer_id)
);
CREATE INDEX signup_referrals_referrer ON signup_referral_rewards(referrer_id, state);
INSERT INTO signup_referral_rewards(invitee_id, referrer_id, state, created_at)
SELECT id, referrer_id, CASE WHEN position <= 20 THEN 'PAID' ELSE 'CAPPED' END, created_at
FROM (SELECT u.id, r.id AS referrer_id, u.created_at,
      row_number() OVER (PARTITION BY r.id ORDER BY u.created_at, u.id) AS position
      FROM users u JOIN users r ON r.referral_code = u.referred_by WHERE u.id <> r.id) old;

CREATE TABLE auth_email_tokens (
    token_hash char(64) PRIMARY KEY,
    user_id varchar(64) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    purpose varchar(8) NOT NULL CHECK (purpose IN ('VERIFY','RESET')),
    email_snapshot varchar(254) NOT NULL,
    token_version integer NOT NULL,
    expires_at timestamptz NOT NULL,
    UNIQUE(user_id, purpose)
);
CREATE INDEX auth_email_tokens_expiry ON auth_email_tokens(expires_at);

CREATE TABLE auth_email_jobs (
    id varchar(36) PRIMARY KEY,
    purpose varchar(8) NOT NULL CHECK (purpose IN ('VERIFY','RESET','NOTICE')),
    email_hash char(64) NOT NULL,
    sealed_payload text NOT NULL,
    user_id varchar(64) REFERENCES users(id) ON DELETE CASCADE,
    token_hash char(64) REFERENCES auth_email_tokens(token_hash) ON DELETE CASCADE,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 6),
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(purpose, email_hash)
);
CREATE INDEX auth_email_jobs_due ON auth_email_jobs(next_attempt_at);

CREATE TABLE auth_email_limits (
    email_hash char(64) NOT NULL,
    purpose varchar(8) NOT NULL CHECK (purpose IN ('VERIFY','RESET')),
    window_started_at timestamptz NOT NULL DEFAULT now(),
    last_requested_at timestamptz NOT NULL DEFAULT now(),
    requests integer NOT NULL DEFAULT 1,
    PRIMARY KEY(email_hash, purpose)
);

-- Amprente HMAC, fara email in clar: impiedica refacerea contului pentru bonusuri repetate (90 zile).
CREATE TABLE auth_signup_claims (
    email_hash char(64) PRIMARY KEY,
    welcome_granted_at timestamptz,
    referral_granted_at timestamptz
);
