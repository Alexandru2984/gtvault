CREATE TABLE weekly_sprint_claims (
    user_id VARCHAR(64) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    week_start DATE NOT NULL,
    sprint_code VARCHAR(48) NOT NULL,
    reward_points INTEGER NOT NULL,
    claimed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, week_start)
);

CREATE TABLE architecture_lab_completions (
    user_id VARCHAR(64) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    lab_id VARCHAR(64) NOT NULL,
    track_id VARCHAR(32) NOT NULL,
    selected_option INTEGER NOT NULL,
    optimal BOOLEAN NOT NULL,
    reward_points INTEGER NOT NULL,
    completed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, lab_id)
);

CREATE TABLE tech_duels (
    id VARCHAR(64) PRIMARY KEY,
    challenger_id VARCHAR(64) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    opponent_id VARCHAR(64) REFERENCES users(id) ON DELETE SET NULL,
    target_opponent_id VARCHAR(64) REFERENCES users(id) ON DELETE SET NULL,
    track_id VARCHAR(32) NOT NULL,
    question_ids JSONB NOT NULL,
    challenger_started_at TIMESTAMPTZ NOT NULL,
    challenger_submitted_at TIMESTAMPTZ,
    challenger_score INTEGER,
    challenger_elapsed_ms BIGINT,
    opponent_started_at TIMESTAMPTZ,
    opponent_submitted_at TIMESTAMPTZ,
    opponent_score INTEGER,
    opponent_elapsed_ms BIGINT,
    status VARCHAR(24) NOT NULL,
    winner_id VARCHAR(64) REFERENCES users(id) ON DELETE SET NULL,
    challenger_reward INTEGER NOT NULL DEFAULT 0,
    opponent_reward INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_tech_duels_open ON tech_duels (status, expires_at DESC) WHERE status = 'OPEN';
CREATE INDEX idx_tech_duels_challenger ON tech_duels (challenger_id, created_at DESC);
CREATE INDEX idx_tech_duels_opponent ON tech_duels (opponent_id, created_at DESC);
