-- V10: Add consolidated user_simulation_progress summary table (<= 120 rows/user/bank)
-- and rename practice_learning_event_inbox -> progress_event_inbox for unified Theory + Simulation ingress.

CREATE TABLE IF NOT EXISTS user_simulation_progress (
    user_id                 UUID         NOT NULL,
    bank_version            VARCHAR(96)  NOT NULL,
    scenario_id             UUID         NOT NULL,
    scenario_number         INTEGER      NOT NULL CHECK (scenario_number BETWEEN 1 AND 120),
    chapter_id              INTEGER      NOT NULL CHECK (chapter_id BETWEEN 1 AND 6),
    scoring_version         VARCHAR(128),
    manifest_sha256         CHAR(64),
    last_license_class      VARCHAR(16),
    best_score              INTEGER      CHECK (best_score BETWEEN 0 AND 5),
    completed_attempt_count INTEGER      NOT NULL DEFAULT 0 CHECK (completed_attempt_count >= 0),
    needs_review            BOOLEAN      NOT NULL DEFAULT FALSE,
    is_bookmarked           BOOLEAN      NOT NULL DEFAULT FALSE,
    bookmarked_at           TIMESTAMPTZ,
    last_studied_at         TIMESTAMPTZ,
    progress_version        BIGINT       NOT NULL DEFAULT 0,
    bookmark_version        BIGINT       NOT NULL DEFAULT 0,
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, bank_version, scenario_id)
);

CREATE INDEX IF NOT EXISTS idx_usp_user_bank
    ON user_simulation_progress (user_id, bank_version, chapter_id);

CREATE INDEX IF NOT EXISTS idx_usp_admin_report
    ON user_simulation_progress (bank_version, last_license_class, last_studied_at)
    WHERE completed_attempt_count > 0;

ALTER TABLE practice_learning_event_inbox RENAME TO progress_event_inbox;
ALTER INDEX IF EXISTS idx_practice_learning_event_inbox_scope RENAME TO idx_progress_event_inbox_theory_scope;

ALTER TABLE progress_event_inbox
    ALTER COLUMN license_class DROP NOT NULL,
    ALTER COLUMN question_id DROP NOT NULL,
    ALTER COLUMN bank_version TYPE VARCHAR(96),
    ADD COLUMN IF NOT EXISTS event_type VARCHAR(40) NOT NULL DEFAULT 'QUESTION_PROGRESS_CHANGED',
    ADD COLUMN IF NOT EXISTS scenario_id UUID;

CREATE INDEX IF NOT EXISTS idx_progress_event_inbox_sim_scope
    ON progress_event_inbox (user_id, bank_version, scenario_id)
    WHERE scenario_id IS NOT NULL;
