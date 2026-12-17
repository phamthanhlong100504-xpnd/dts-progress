package com.dts.progress.service;

import com.dts.progress.dto.response.LearningBankCatalogResponse;
import com.dts.progress.dto.response.LearningOverviewResponse;
import com.dts.progress.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LearningOverviewServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private PracticeLearningBankClient catalogClient;

    private LearningOverviewService service;

    @BeforeEach
    void setUp() {
        service = new LearningOverviewService(jdbcTemplate, new TheoryCatalogResolver(catalogClient));
    }

    @Test
    void clampsOverflowCountsInsteadOfThrowingConflict() throws Exception {
        UUID userId = UUID.randomUUID();
        LearningBankCatalogResponse catalog = new LearningBankCatalogResponse(
                "A1",
                "dts-2026-250-v1",
                15,
                2,
                List.of(new LearningBankCatalogResponse.Chapter(3, "Kỹ thuật lái xe", 15, 2))
        );
        when(catalogClient.get("A1", "Bearer tok")).thenReturn(catalog);

        doAnswer(inv -> {
            RowCallbackHandler handler = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getInt("chapter_id")).thenReturn(3);
            when(rs.getInt("learned")).thenReturn(20);
            when(rs.getInt("review")).thenReturn(17);
            when(rs.getInt("critical")).thenReturn(5);
            when(rs.getTimestamp("last_studied_at")).thenReturn(Timestamp.from(Instant.parse("2026-12-09T01:00:00Z")));
            handler.processRow(rs);
            return null;
        }).when(jdbcTemplate).query(anyString(), any(RowCallbackHandler.class), eq(userId), eq("A1"), eq("dts-2026-250-v1"));

        LearningOverviewResponse response = service.get(userId, "a1", "Bearer tok");

        assertEquals("A1", response.licenseClass());
        assertEquals(15, response.overall().learnedQuestions());
        assertEquals(2, response.critical().criticalStudiedQuestions());
        assertEquals(1, response.chapters().size());
        assertEquals(15, response.chapters().get(0).learnedQuestions());
        assertEquals(15, response.chapters().get(0).needReviewCount());
        assertEquals(2, response.chapters().get(0).criticalStudiedQuestions());
        assertEquals("COMPLETED", response.chapters().get(0).status());
    }

    @Test
    void fallsBackToDefaultCatalogWhenPracticeUnavailable() {
        UUID userId = UUID.randomUUID();
        when(catalogClient.get("B", "Bearer tok"))
                .thenThrow(BusinessException.of("PRACTICE_UNAVAILABLE", "down", HttpStatus.BAD_GATEWAY));

        LearningOverviewResponse response = service.get(userId, "B", "Bearer tok");

        assertEquals("dts-2026-600-v1", response.bankVersion());
        assertEquals(600, response.overall().totalQuestions());
        assertEquals(6, response.chapters().size());
    }
}
