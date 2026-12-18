package com.dts.progress.service;

import com.dts.progress.dto.event.PracticeQuestionProgressEvent;
import com.dts.progress.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QuestionLearningProjectionServiceUnitTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Test
    void criticalWrongAnswerMarksLearnedAndFlagsNeedsReview() {
        QuestionLearningProjectionService service = new QuestionLearningProjectionService(jdbcTemplate);
        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant studiedAt = Instant.parse("2026-12-09T15:40:00Z");

        when(jdbcTemplate.update(
                anyString(),
                eq(eventId), eq(123L), eq(userId), eq("B2"), eq("dts-2026-600-v1"), eq(501)
        )).thenReturn(1);

        PracticeQuestionProgressEvent event = new PracticeQuestionProgressEvent(
                eventId,
                "QUESTION_PROGRESS_CHANGED",
                1,
                "dts-practice",
                123L,
                userId,
                "B2",
                "dts-2026-600-v1",
                501,
                6,
                true,
                "CRITICAL",
                true,
                true,
                studiedAt,
                " C ",
                false
        );

        service.apply(event);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(
                sqlCaptor.capture(),
                eq(userId), eq("B2"), eq("dts-2026-600-v1"), eq(501), eq(6), eq(true),
                eq(false), eq(true), eq(true),
                eq(0L), eq(123L), eq(123L),
                any(), eq(null),
                eq("C"), eq(false),
                any(), eq("C"), any(),
                eq(false), eq(true)
        );

        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("user_question_progress.critical_learned OR EXCLUDED.critical_learned"));
        assertTrue(sql.contains("last_wrong_answer"));
    }

    @Test
    void criticalCorrectAnswerDoesNotClearExistingNeedsReview() {
        QuestionLearningProjectionService service = new QuestionLearningProjectionService(jdbcTemplate);
        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant studiedAt = Instant.parse("2026-12-09T15:42:00Z");

        when(jdbcTemplate.update(
                anyString(),
                eq(eventId), eq(124L), eq(userId), eq("B"), eq("dts-2026-600-v1"), eq(501)
        )).thenReturn(1);

        PracticeQuestionProgressEvent event = new PracticeQuestionProgressEvent(
                eventId,
                "QUESTION_PROGRESS_CHANGED",
                1,
                "dts-practice",
                124L,
                userId,
                "B",
                "dts-2026-600-v1",
                501,
                6,
                true,
                "CRITICAL",
                true,
                null,
                studiedAt,
                "B",
                true
        );

        service.apply(event);

        verify(jdbcTemplate).update(
                anyString(),
                eq(userId), eq("B"), eq("dts-2026-600-v1"), eq(501), eq(6), eq(true),
                eq(false), eq(true), eq(false),
                eq(0L), eq(124L), eq(0L),
                any(), eq(null),
                eq("B"), eq(true),
                any(), eq(null), eq(null),
                eq(false), eq(false)
        );
    }

    @Test
    void wrongReviewCorrectAnswerClearsNeedsReview() {
        QuestionLearningProjectionService service = new QuestionLearningProjectionService(jdbcTemplate);
        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant studiedAt = Instant.parse("2026-12-09T15:45:00Z");

        when(jdbcTemplate.update(
                anyString(),
                eq(eventId), eq(125L), eq(userId), eq("B"), eq("dts-2026-600-v1"), eq(501)
        )).thenReturn(1);

        PracticeQuestionProgressEvent event = new PracticeQuestionProgressEvent(
                eventId,
                "QUESTION_PROGRESS_CHANGED",
                1,
                "dts-practice",
                125L,
                userId,
                "B",
                "dts-2026-600-v1",
                501,
                6,
                true,
                "REVIEW",
                null,
                false,
                studiedAt,
                "B",
                true
        );

        service.apply(event);

        verify(jdbcTemplate).update(
                anyString(),
                eq(userId), eq("B"), eq("dts-2026-600-v1"), eq(501), eq(6), eq(true),
                eq(false), eq(false), eq(false),
                eq(0L), eq(0L), eq(125L),
                eq(null), any(),
                eq("B"), eq(true),
                any(), eq(null), eq(null),
                eq(true), eq(false)
        );
    }

    @Test
    void criticalEventCannotDirectlyClearNeedsReview() {
        QuestionLearningProjectionService service = new QuestionLearningProjectionService(jdbcTemplate);
        PracticeQuestionProgressEvent invalid = new PracticeQuestionProgressEvent(
                UUID.randomUUID(),
                "QUESTION_PROGRESS_CHANGED",
                1,
                "dts-practice",
                126L,
                UUID.randomUUID(),
                "B",
                "dts-2026-600-v1",
                501,
                6,
                true,
                "CRITICAL",
                true,
                false,
                Instant.now(),
                "B",
                true
        );

        assertThrows(BusinessException.class, () -> service.apply(invalid));
    }

    @Test
    void examMissCannotSupplyAChapterAnswer() {
        var service = new QuestionLearningProjectionService(jdbcTemplate);
        var now = Instant.now();
        var mixed = new PracticeQuestionProgressEvent(
                UUID.randomUUID(), "QUESTION_PROGRESS_CHANGED", 1, "dts-practice",
                now.toEpochMilli(), UUID.randomUUID(), "B", "dts-2026-600-v1",
                601, 1, false, "REVIEW", null, true, now, "D", false, "D");
        assertThrows(BusinessException.class, () -> service.apply(mixed));
        org.mockito.Mockito.verifyNoInteractions(jdbcTemplate);
    }
}
