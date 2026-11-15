-- Breasla din momentul fiecarei miscari de puncte: contributiile nu se muta cand membrul schimba breasla.
-- Istoricul existent primeste breasla curenta a membrului (singura informatie disponibila).
ALTER TABLE point_transactions ADD COLUMN guild_id varchar(32);
UPDATE point_transactions t SET guild_id = coalesce(u.guild_id, 'JAVA_KNIGHTS') FROM users u WHERE u.id = t.user_id;
CREATE INDEX idx_point_tx_guild_created ON point_transactions (guild_id, created_at) WHERE guild_id IS NOT NULL;

-- Provocarea saptamanala a fiecarei bresle. Tinta se fixeaza la crearea saptamanii.
CREATE TABLE guild_challenges (
    week_start date NOT NULL CHECK (extract(isodow FROM week_start) = 1),
    guild_id varchar(32) NOT NULL,
    kind varchar(16) NOT NULL,
    target integer NOT NULL CHECK (target > 0),
    active_members integer NOT NULL CHECK (active_members >= 0),
    reward integer NOT NULL CHECK (reward >= 0),
    created_at timestamptz NOT NULL,
    closed_at timestamptz,
    final_progress bigint,
    completed boolean,
    rewarded_members integer,
    PRIMARY KEY (week_start, guild_id)
);

-- Cel mult un premiu de provocare pe membru si saptamana, chiar daca a schimbat breasla.
CREATE TABLE guild_challenge_rewards (
    week_start date NOT NULL,
    guild_id varchar(32) NOT NULL,
    user_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    contribution bigint NOT NULL CHECK (contribution > 0),
    prize integer NOT NULL CHECK (prize >= 0),
    PRIMARY KEY (week_start, user_id),
    FOREIGN KEY (week_start, guild_id) REFERENCES guild_challenges (week_start, guild_id) ON DELETE CASCADE
);
CREATE INDEX idx_guild_challenge_rewards_user ON guild_challenge_rewards (user_id);
