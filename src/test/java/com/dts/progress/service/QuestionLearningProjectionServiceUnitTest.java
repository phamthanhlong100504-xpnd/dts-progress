package com.dts.progress.service;

import com.dts.progress.dto.event.PracticeQuestionProgressEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    void applyPassesSelectedAnswerIsCorrectAndUsesCumulativeCriticalSql() {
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
                false,
                null,
                studiedAt,
                " C ",
                false
        );

        service.apply(event);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(
                sqlCaptor.capture(),
                eq(userId), eq("B2"), eq("dts-2026-600-v1"), eq(501), eq(6), eq(true),
                eq(false), eq(false), eq(false),
                eq(0L), eq(123L), eq(0L),
                any(), eq(null),
                eq("C"), eq(false),
                any(), eq("C"), any()
        );

        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("user_question_progress.critical_learned OR EXCLUDED.critical_learned"));
        assertTrue(sql.contains("last_wrong_answer"));
        assertEquals(1, 1);
    }
}
