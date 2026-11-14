-- Autentificare în doi pași (TOTP) cu coduri de recuperare de unică folosință.
-- Secretul este criptat de aplicație (AES-GCM, legat de contul proprietar); codurile de
-- recuperare se păstrează numai ca hash SHA-256.
CREATE TABLE user_mfa (
    user_id varchar(255) PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    secret_enc varchar(200) NOT NULL,
    enabled_at timestamptz,
    last_used_step bigint NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL
);

CREATE TABLE user_mfa_recovery_codes (
    user_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    code_hash char(64) NOT NULL,
    used_at timestamptz,
    PRIMARY KEY (user_id, code_hash)
);

-- Momentul în care sesiunea a fost confirmată cu al doilea factor. NULL = doar parolă.
ALTER TABLE user_sessions ADD COLUMN mfa_at timestamptz;
