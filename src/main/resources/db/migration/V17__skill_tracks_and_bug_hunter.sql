CREATE TABLE skill_module_completions (
    user_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    track_id varchar(32) NOT NULL,
    module_id varchar(64) NOT NULL,
    score integer NOT NULL CHECK (score >= 0),
    total_questions integer NOT NULL CHECK (total_questions > 0 AND score <= total_questions),
    reward_points integer NOT NULL CHECK (reward_points >= 0),
    completed_at timestamptz NOT NULL,
    PRIMARY KEY (user_id, module_id)
);
CREATE INDEX idx_skill_completions_user_track ON skill_module_completions (user_id, track_id);

CREATE TABLE bug_hunter_attempts (
    user_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    game_date date NOT NULL,
    challenge_id varchar(64) NOT NULL,
    track_id varchar(32) NOT NULL,
    title text NOT NULL,
    language varchar(24) NOT NULL,
    selected_line integer NOT NULL CHECK (selected_line >= 1),
    buggy_line integer NOT NULL CHECK (buggy_line >= 1),
    selected_fix integer NOT NULL CHECK (selected_fix >= 0),
    correct_fix integer NOT NULL CHECK (correct_fix >= 0),
    solved boolean NOT NULL,
    reward_points integer NOT NULL CHECK (reward_points >= 0),
    completed_at timestamptz NOT NULL,
    PRIMARY KEY (user_id, game_date),
    CHECK (solved OR reward_points <= 40)
);
CREATE INDEX idx_bug_hunter_date ON bug_hunter_attempts (game_date, solved);
