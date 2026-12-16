package com.dts.progress.service;

import com.dts.progress.dto.event.PracticeQuestionProgressEvent;
import com.dts.progress.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Service
@RequiredArgsConstructor
public class QuestionLearningProjectionService {

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public void apply(PracticeQuestionProgressEvent event) {
        validate(event);

        int inserted = jdbcTemplate.update("""
                INSERT INTO progress_event_inbox
                    (event_id, event_sequence, user_id, license_class,
                     bank_version, question_id, event_type)
                VALUES (?, ?, ?, ?, ?, ?, 'QUESTION_PROGRESS_CHANGED')
                ON CONFLICT (event_id) DO NOTHING
                """,
                event.eventId(), event.eventSequence(), event.userId(),
                event.licenseClass(), event.bankVersion(), event.questionId());

        if (inserted == 0) {
            return;
        }

        boolean chapter = "CHAPTER".equals(event.dimension());
        boolean critical = "CRITICAL".equals(event.dimension());
        boolean review = "REVIEW".equals(event.dimension());

        OffsetDateTime studiedAt =
                event.studiedAt().atOffset(ZoneOffset.UTC);
        String sanitizedAnswer = (event.selectedAnswer() != null && !event.selectedAnswer().isBlank())
                ? event.selectedAnswer().trim()
                : null;
        if (sanitizedAnswer != null && sanitizedAnswer.length() > 10) {
            throw BusinessException.badRequest("selectedAnswer must be at most 10 characters");
        }
        Boolean isCorrect = event.isCorrect();
        boolean recordWrongSnapshot = sanitizedAnswer != null && Boolean.FALSE.equals(isCorrect);
        boolean clearReview = review && Boolean.FALSE.equals(event.needsReview());
        boolean flagReview = Boolean.TRUE.equals(event.needsReview());
        long reviewVersion = (review || flagReview) ? event.eventSequence() : 0L;

        jdbcTemplate.update("""
                INSERT INTO user_question_progress (
                    user_id, license_class, bank_version, question_id,
                    chapter_id, is_critical, chapter_learned, critical_learned,
                    needs_review, chapter_version, critical_version,
                    review_version, last_studied_at, last_reviewed_at,
                    selected_answer, is_correct, last_answered_at,
                    last_wrong_answer, last_wrong_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, license_class, bank_version, question_id)
                DO UPDATE SET
                    chapter_learned = CASE
                        WHEN EXCLUDED.chapter_version > user_question_progress.chapter_version
                        THEN EXCLUDED.chapter_learned
                        ELSE user_question_progress.chapter_learned END,
                    critical_learned = CASE
                        WHEN EXCLUDED.critical_version > user_question_progress.critical_version
                        THEN (user_question_progress.critical_learned OR EXCLUDED.critical_learned)
                        ELSE user_question_progress.critical_learned END,
                    needs_review = CASE
                        WHEN EXCLUDED.review_version > user_question_progress.review_version
                        THEN CASE
                            WHEN ? THEN FALSE
                            WHEN ? THEN TRUE
                            ELSE user_question_progress.needs_review
                        END
                        ELSE user_question_progress.needs_review END,
                    last_studied_at = CASE
                        WHEN EXCLUDED.chapter_version > user_question_progress.chapter_version
                          OR EXCLUDED.critical_version > user_question_progress.critical_version
                        THEN GREATEST(user_question_progress.last_studied_at,
                                      EXCLUDED.last_studied_at)
                        ELSE user_question_progress.last_studied_at END,
                    last_reviewed_at = CASE
                        WHEN EXCLUDED.review_version > user_question_progress.review_version
                        THEN GREATEST(user_question_progress.last_reviewed_at,
                                      EXCLUDED.last_reviewed_at)
                        ELSE user_question_progress.last_reviewed_at END,
                    selected_answer = CASE
                        WHEN EXCLUDED.selected_answer IS NOT NULL
                         AND (EXCLUDED.chapter_version > user_question_progress.chapter_version
                              OR EXCLUDED.critical_version > user_question_progress.critical_version
                              OR EXCLUDED.review_version > user_question_progress.review_version
                              OR user_question_progress.selected_answer IS NULL)
                        THEN EXCLUDED.selected_answer
                        ELSE user_question_progress.selected_answer END,
                    is_correct = CASE
                        WHEN EXCLUDED.selected_answer IS NOT NULL
                         AND EXCLUDED.is_correct IS NOT NULL
                         AND (EXCLUDED.chapter_version > user_question_progress.chapter_version
                              OR EXCLUDED.critical_version > user_question_progress.critical_version
                              OR EXCLUDED.review_version > user_question_progress.review_version
                              OR user_question_progress.is_correct IS NULL)
                        THEN EXCLUDED.is_correct
                        ELSE user_question_progress.is_correct END,
                    last_answered_at = CASE
                        WHEN EXCLUDED.selected_answer IS NOT NULL
                         AND (EXCLUDED.chapter_version > user_question_progress.chapter_version
                              OR EXCLUDED.critical_version > user_question_progress.critical_version
                              OR EXCLUDED.review_version > user_question_progress.review_version
                              OR user_question_progress.last_answered_at IS NULL)
                        THEN COALESCE(EXCLUDED.last_answered_at, user_question_progress.last_answered_at)
                        ELSE user_question_progress.last_answered_at END,
                    last_wrong_answer = CASE
                        WHEN EXCLUDED.last_wrong_answer IS NOT NULL
                         AND (EXCLUDED.chapter_version > user_question_progress.chapter_version
                              OR EXCLUDED.critical_version > user_question_progress.critical_version
                              OR EXCLUDED.review_version > user_question_progress.review_version
                              OR user_question_progress.last_wrong_answer IS NULL)
                        THEN EXCLUDED.last_wrong_answer
                        ELSE user_question_progress.last_wrong_answer END,
                    last_wrong_at = CASE
                        WHEN EXCLUDED.last_wrong_at IS NOT NULL
                         AND (EXCLUDED.chapter_version > user_question_progress.chapter_version
                              OR EXCLUDED.critical_version > user_question_progress.critical_version
                              OR EXCLUDED.review_version > user_question_progress.review_version
                              OR user_question_progress.last_wrong_at IS NULL)
                        THEN GREATEST(user_question_progress.last_wrong_at, EXCLUDED.last_wrong_at)
                        ELSE user_question_progress.last_wrong_at END,
                    chapter_version = GREATEST(user_question_progress.chapter_version,
                                               EXCLUDED.chapter_version),
                    critical_version = GREATEST(user_question_progress.critical_version,
                                                EXCLUDED.critical_version),
                    review_version = GREATEST(user_question_progress.review_version,
                                              EXCLUDED.review_version),
                    chapter_id = EXCLUDED.chapter_id,
                    is_critical = EXCLUDED.is_critical
                """,
                event.userId(), event.licenseClass(), event.bankVersion(),
                event.questionId(), event.chapterId(), event.critical(),
                chapter && Boolean.TRUE.equals(event.learned()),
                critical && Boolean.TRUE.equals(event.learned()),
                flagReview,
                chapter ? event.eventSequence() : 0L,
                critical ? event.eventSequence() : 0L,
                reviewVersion,
                review ? null : studiedAt,
                review ? studiedAt : null,
                sanitizedAnswer,
                isCorrect,
                sanitizedAnswer != null ? studiedAt : null,
                recordWrongSnapshot ? sanitizedAnswer : null,
                recordWrongSnapshot ? studiedAt : null,
                clearReview,
                flagReview
        );
    }

    private static void validate(PracticeQuestionProgressEvent event) {
        if (event == null || event.eventId() == null
                || !"QUESTION_PROGRESS_CHANGED".equals(event.eventType())
                || !Integer.valueOf(1).equals(event.schemaVersion())
                || !"dts-practice".equals(event.source())
                || event.eventSequence() == null || event.eventSequence() <= 0
                || event.userId() == null
                || event.licenseClass() == null || event.licenseClass().isBlank()
                || event.bankVersion() == null || event.bankVersion().isBlank()
                || event.questionId() == null || event.questionId() <= 0
                || event.chapterId() == null || event.chapterId() <= 0
                || event.critical() == null || event.studiedAt() == null
                || !("CHAPTER".equals(event.dimension())
                     || "CRITICAL".equals(event.dimension())
                     || "REVIEW".equals(event.dimension()))
                || ("REVIEW".equals(event.dimension())
                    ? event.needsReview() == null || event.learned() != null
                    : event.learned() == null || Boolean.FALSE.equals(event.needsReview()))) {
            throw BusinessException.badRequest(
                    "Invalid Practice question progress event"
            );
        }
    }
}