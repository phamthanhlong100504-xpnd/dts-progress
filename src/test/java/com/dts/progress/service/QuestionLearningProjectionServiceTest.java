package com.dts.progress.service;

import com.dts.progress.dto.event.PracticeQuestionProgressEvent;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.UUID;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Testcontainers
class QuestionLearningProjectionServiceTest {

    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("dts_progress")
                    .withUsername("postgres")
                    .withPassword("postgres");

    static JdbcTemplate jdbc;
    static QuestionLearningProjectionService service;

    @BeforeAll
    static void migrate() {
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(),
                        postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration")
                .load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()));
        service = new QuestionLearningProjectionService(jdbc);
    }

    @Test
    void repeatedStudyAndReplayCountOneDistinctQuestion() {
        UUID user = UUID.randomUUID();
        PracticeQuestionProgressEvent first = event(
                user, "A1", 601, 101L, "CHAPTER", true, null);
        service.apply(first);
        service.apply(first);
        service.apply(event(user, "A1", 601, 102L, "CHAPTER", true, null));

        assertEquals(1, count("""
                SELECT count(*) FROM user_question_progress
                WHERE user_id = ? AND license_class = 'A1'
                  AND chapter_learned
                """, user));
        assertEquals(2, count("""
                SELECT count(*) FROM progress_event_inbox
                WHERE user_id = ?
                """, user));
    }

    @Test
    void oldWrongEventCannotUndoNewCorrectAnswer() {
        UUID user = UUID.randomUUID();
        service.apply(event(user, "A1", 601, 202L, "REVIEW", null, false));
        service.apply(event(user, "A1", 601, 201L, "REVIEW", null, true));
        assertEquals(false, jdbc.queryForObject("""
                SELECT needs_review FROM user_question_progress
                WHERE user_id = ? AND license_class = 'A1' AND question_id = 601
                """, Boolean.class, user));
    }

    @Test
    void sameQuestionIsIndependentAcrossUserLicenseAndBank() {
        UUID firstUser = UUID.randomUUID();
        UUID otherUser = UUID.randomUUID();
        service.apply(event(firstUser, "A1", 601, 301L, "CHAPTER", true, null));
        service.apply(event(firstUser, "C1", 601, 302L, "CHAPTER", true, null));
        service.apply(event(otherUser, "A1", 601, 303L, "CHAPTER", true, null));

        PracticeQuestionProgressEvent newBank = event(
                firstUser, "A1", 601, 304L, "CHAPTER", true, null);
        service.apply(new PracticeQuestionProgressEvent(
                newBank.eventId(), newBank.eventType(), newBank.schemaVersion(),
                newBank.source(), newBank.eventSequence(), newBank.userId(),
                newBank.licenseClass(), "dts-2027-v1", newBank.questionId(),
                newBank.chapterId(), newBank.critical(), newBank.dimension(),
                newBank.learned(), newBank.needsReview(), newBank.studiedAt()));

        assertEquals(4, count("""
                SELECT count(*) FROM user_question_progress
                WHERE question_id = 601
                  AND user_id IN (?, ?)
                """, firstUser, otherUser));
        assertEquals(1, count("""
                SELECT count(*) FROM user_question_progress
                WHERE user_id = ? AND license_class = 'A1'
                  AND bank_version = 'dts-2026-600-v1'
                """, firstUser));
    }

    @Test
    void criticalStudyAddsOneEvenAfterChapterStudy() {
        UUID user = UUID.randomUUID();
        service.apply(event(user, "A1", 601, 401L, "CHAPTER", true, null));
        service.apply(event(user, "A1", 601, 402L, "CRITICAL", true, null));
        assertEquals(1, count("""
                SELECT count(*) FROM user_question_progress
                WHERE user_id = ? AND is_critical
                  AND (chapter_learned OR critical_learned)
                """, user));
    }

    private static PracticeQuestionProgressEvent event(
            UUID userId, String license, int questionId, long sequence,
            String dimension, Boolean learned, Boolean needsReview
    ) {
        return new PracticeQuestionProgressEvent(
                UUID.randomUUID(), "QUESTION_PROGRESS_CHANGED", 1,
                "dts-practice", sequence, userId, license,
                "dts-2026-600-v1", questionId, 1, true,
                dimension, learned, needsReview, Instant.now());
    }

    private static long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private PracticeQuestionProgressEvent review(UUID user, Instant at, String examWrong, String answer) {
        return new PracticeQuestionProgressEvent(UUID.randomUUID(), "QUESTION_PROGRESS_CHANGED",
                1, "dts-practice", at.toEpochMilli(), user, "A1", "dts-2026-600-v1",
                601, 1, false, "REVIEW", null, examWrong != null, at, answer,
                answer == null ? null : Boolean.TRUE, examWrong);
    }

    @Test
    void examMissIsNotChapterLearningAndRedeliveryCannotReopenReview() {
        UUID user = UUID.randomUUID();
        Instant at = Instant.parse("2026-01-01T00:00:00Z");
        var miss = review(user, at, "D", null);
        service.apply(miss);
        assertEquals(1, count("""
                SELECT count(*) FROM user_question_progress WHERE user_id = ?
                  AND needs_review AND last_wrong_answer = 'D' AND last_wrong_at IS NOT NULL
                  AND NOT chapter_learned AND NOT critical_learned AND selected_answer IS NULL
                  AND is_correct IS NULL AND last_answered_at IS NULL
                """, user));
        service.apply(review(user, at.plusSeconds(1), null, "B"));
        service.apply(miss);
        service.apply(review(user, at.minusSeconds(1), "C", null));
        assertEquals(1, count("""
                SELECT count(*) FROM user_question_progress WHERE user_id = ?
                  AND NOT needs_review AND selected_answer = 'B' AND is_correct AND last_wrong_answer = 'D'
                """, user));
        assertEquals(3, count("SELECT count(*) FROM progress_event_inbox WHERE user_id = ?", user));
    }

    @Test
    void delayedExamMissRespectsNewerReviewAndLaterMissCanReopenIt() {
        UUID user = UUID.randomUUID();
        Instant at = Instant.parse("2026-01-01T00:00:00Z");
        service.apply(review(user, at, null, "B"));
        service.apply(review(user, at.minusSeconds(1), "C", null));
        assertEquals(1, count("""
                SELECT count(*) FROM user_question_progress WHERE user_id = ?
                  AND NOT needs_review AND selected_answer = 'B' AND last_wrong_answer = 'C'
                """, user));
        service.apply(review(user, at.plusSeconds(1), "D", null));
        assertEquals(1, count("""
                SELECT count(*) FROM user_question_progress WHERE user_id = ?
                  AND needs_review AND last_wrong_answer = 'D' AND selected_answer = 'B' AND is_correct
                """, user));
    }

    @Test
    void aDelayedCorrectReviewCannotClearANewerChapterMistake() {
        UUID user = UUID.randomUUID();
        Instant at = Instant.parse("2026-01-01T00:00:00Z");
        service.apply(review(user, at, "D", null));
        jdbc.update("""
                UPDATE user_question_progress SET last_wrong_answer = 'A', selected_answer = 'A',
                    last_answered_at = last_wrong_at + interval '2 seconds',
                    last_wrong_at = last_wrong_at + interval '2 seconds', is_correct = false
                WHERE user_id = ?
                """, user);
        service.apply(review(user, at.plusSeconds(1), null, "B"));
        assertEquals(1, count("""
                SELECT count(*) FROM user_question_progress WHERE user_id = ?
                  AND needs_review AND selected_answer = 'A' AND NOT is_correct AND last_wrong_answer = 'A'
                """, user));
    }

    @Test
    void receiptLookupRequiresTheSameLearnerLicenseAndBank() {
        UUID user = UUID.randomUUID();
        var miss = review(user, Instant.parse("2026-12-18T08:00:00Z"), "C", null);
        service.apply(miss);
        var ids = List.of(miss.eventId(), UUID.randomUUID());
        String bank = miss.bankVersion();
        assertEquals(List.of(miss.eventId()), service.received(user, "A1", bank, ids));
        assertEquals(List.of(), service.received(UUID.randomUUID(), "A1", bank, ids));
        assertEquals(List.of(), service.received(user, "B", bank, ids));
        assertEquals(List.of(), service.received(user, "A1", "other", ids));
    }
}
