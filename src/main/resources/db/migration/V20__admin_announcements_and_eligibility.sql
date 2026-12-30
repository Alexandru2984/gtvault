-- Targeted admin announcements with an auditable history and per-product activity eligibility.

CREATE TABLE admin_announcements (
    id               varchar(64)  PRIMARY KEY,
    admin_id         varchar(255) REFERENCES users(id) ON DELETE SET NULL,
    title            varchar(140) NOT NULL,
    body             varchar(500),
    link             varchar(130),
    target_guild     varchar(32),
    min_tier         varchar(16),
    verified_only    boolean      NOT NULL DEFAULT false,
    recipients_count integer      NOT NULL CHECK (recipients_count >= 0),
    created_at       timestamptz  NOT NULL
);
CREATE INDEX idx_admin_announcements_created ON admin_announcements (created_at DESC);

-- Defaults keep every existing product purchasable exactly as before; administrators opt in per product.
ALTER TABLE rewards
    ADD COLUMN min_xp            integer NOT NULL DEFAULT 0 CHECK (min_xp BETWEEN 0 AND 1000000),
    ADD COLUMN min_activity_days integer NOT NULL DEFAULT 0 CHECK (min_activity_days BETWEEN 0 AND 365);

CREATE INDEX IF NOT EXISTS idx_point_tx_user_type_date ON point_transactions (user_id, type, created_at);
