-- Sezoane lunare de clasament. Rândul unui sezon se creează la închidere, în aceeași tranzacție
-- cu rezultatele și premiile; existența lui marchează sezonul ca închis.
CREATE TABLE leaderboard_seasons (
    id char(7) PRIMARY KEY CHECK (id ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    closed_at timestamptz NOT NULL,
    participants integer NOT NULL CHECK (participants >= 0),
    CHECK (ends_at > starts_at)
);

CREATE TABLE season_results (
    season_id char(7) NOT NULL REFERENCES leaderboard_seasons(id) ON DELETE CASCADE,
    user_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    rank integer NOT NULL CHECK (rank BETWEEN 1 AND 100),
    xp bigint NOT NULL CHECK (xp > 0),
    prize integer NOT NULL CHECK (prize >= 0),
    PRIMARY KEY (season_id, user_id),
    UNIQUE (season_id, rank)
);
CREATE INDEX idx_season_results_user ON season_results(user_id, season_id DESC);
