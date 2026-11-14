-- Întrebări și răspunsuri pe paginile de produs, cu voturi „util” și raportări moderate.
CREATE TABLE product_questions (
    id varchar(40) PRIMARY KEY,
    reward_id varchar(255) NOT NULL REFERENCES rewards(id) ON DELETE CASCADE,
    user_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    body varchar(300) NOT NULL CHECK (char_length(body) BETWEEN 10 AND 300),
    created_at timestamptz NOT NULL,
    hidden boolean NOT NULL DEFAULT false
);
CREATE INDEX idx_questions_reward ON product_questions (reward_id, created_at DESC);
CREATE INDEX idx_questions_user ON product_questions (user_id);

CREATE TABLE product_answers (
    id varchar(40) PRIMARY KEY,
    question_id varchar(40) NOT NULL REFERENCES product_questions(id) ON DELETE CASCADE,
    user_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    body varchar(600) NOT NULL CHECK (char_length(body) BETWEEN 2 AND 600),
    official boolean NOT NULL DEFAULT false,
    helpful_count integer NOT NULL DEFAULT 0 CHECK (helpful_count >= 0),
    created_at timestamptz NOT NULL,
    hidden boolean NOT NULL DEFAULT false,
    CONSTRAINT ux_answer_user_question UNIQUE (question_id, user_id)
);
CREATE INDEX idx_answers_user ON product_answers (user_id);

CREATE TABLE product_answer_votes (
    answer_id varchar(40) NOT NULL REFERENCES product_answers(id) ON DELETE CASCADE,
    user_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL,
    PRIMARY KEY (answer_id, user_id)
);
CREATE INDEX idx_answer_votes_user ON product_answer_votes (user_id);

-- Exact una dintre țintă: întrebare sau răspuns. Cheile externe elimină raportările odată cu ținta.
CREATE TABLE product_qa_reports (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    question_id varchar(40) REFERENCES product_questions(id) ON DELETE CASCADE,
    answer_id varchar(40) REFERENCES product_answers(id) ON DELETE CASCADE,
    user_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    reason varchar(32) NOT NULL,
    created_at timestamptz NOT NULL,
    CHECK ((question_id IS NULL) <> (answer_id IS NULL))
);
CREATE UNIQUE INDEX ux_qa_report_question ON product_qa_reports (question_id, user_id) WHERE question_id IS NOT NULL;
CREATE UNIQUE INDEX ux_qa_report_answer ON product_qa_reports (answer_id, user_id) WHERE answer_id IS NOT NULL;
CREATE INDEX idx_qa_reports_user ON product_qa_reports (user_id);
