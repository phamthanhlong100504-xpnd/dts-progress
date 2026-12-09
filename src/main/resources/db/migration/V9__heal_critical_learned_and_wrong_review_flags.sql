-- V9__heal_critical_learned_and_wrong_review_flags.sql
-- Any answered critical question (correct or wrong) counts as learned.
-- Any wrongly answered critical question not yet flagged for review is added to needs_review.

UPDATE user_question_progress
SET critical_learned = TRUE
WHERE is_critical IS TRUE
  AND critical_learned IS FALSE
  AND (selected_answer IS NOT NULL OR chapter_learned IS TRUE);

UPDATE user_question_progress
SET needs_review = TRUE,
    last_wrong_answer = COALESCE(last_wrong_answer, selected_answer),
    last_wrong_at = COALESCE(last_wrong_at, last_answered_at, last_studied_at)
WHERE is_critical IS TRUE
  AND is_correct IS FALSE
  AND needs_review IS FALSE;
