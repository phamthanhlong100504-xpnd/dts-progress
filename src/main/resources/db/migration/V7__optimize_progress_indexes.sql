-- V7: Optimize indexes for bank_version-scoped queries, admin reporting, and dashboard counts.

CREATE INDEX IF NOT EXISTS idx_uqp_user_license_bank_bookmarked
    ON user_question_progress (user_id, license_class, bank_version, chapter_id)
    WHERE is_bookmarked IS TRUE;

CREATE INDEX IF NOT EXISTS idx_uqp_user_license_bank_wrong
    ON user_question_progress (user_id, license_class, bank_version)
    WHERE needs_review IS TRUE;

CREATE INDEX IF NOT EXISTS idx_uqp_user_license_bank_critical
    ON user_question_progress (user_id, license_class, bank_version)
    WHERE is_critical IS TRUE;

CREATE INDEX IF NOT EXISTS idx_uqp_last_studied_at
    ON user_question_progress (last_studied_at)
    WHERE last_studied_at IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_uqp_last_reviewed_at
    ON user_question_progress (last_reviewed_at)
    WHERE last_reviewed_at IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_study_sessions_user_type_status
    ON study_sessions (user_id, session_type, status);
