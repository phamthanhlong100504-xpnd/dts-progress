package com.dts.progress.service;

import com.dts.progress.dto.response.LearnerProgressModels.BookmarksOverview;
import com.dts.progress.dto.response.LearnerProgressModels.ChapterOverview;
import com.dts.progress.dto.response.LearnerProgressModels.CriticalOverview;
import com.dts.progress.dto.response.LearningBankCatalogResponse;
import com.dts.progress.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LearnerStudyProgressServiceTest {

    @Mock
    private JdbcTemplate jdbc;

    @Mock
    private PracticeLearningBankClient catalogClient;

    private LearnerStudyProgressService service;

    @BeforeEach
    void setUp() {
        service = new LearnerStudyProgressService(jdbc, new TheoryCatalogResolver(catalogClient), catalogClient);
    }

    @Test
    void usesCanonicalCatalogAndScopesQueriesByBankVersion() {
        UUID userId = UUID.randomUUID();
        LearningBankCatalogResponse catalog = new LearningBankCatalogResponse(
                "A1",
                "dts-a1-v2",
                250,
                20,
                List.of(
                        new LearningBankCatalogResponse.Chapter(1, "Chương 1", 100, 10),
                        new LearningBankCatalogResponse.Chapter(2, "Chương 2", 150, 10)
                )
        );
        when(catalogClient.get("A1", "Bearer tok")).thenReturn(catalog);

        ChapterOverview overview = service.getChapterOverview(userId, "a1", "Bearer tok");
        assertEquals("A1", overview.licenseClass());
        assertEquals("dts-a1-v2", overview.bankVersion());
        assertEquals(250, overview.totalQuestions());
        assertEquals(2, overview.chapters().size());

        CriticalOverview critical = service.getCriticalOverview(userId, "A1", "Bearer tok");
        assertEquals(20, critical.totalQuestions());
        assertEquals(20, critical.unlearned());

        verify(jdbc).query(
                argThat((String sql) -> sql.contains("selected_answer IS NOT NULL") && sql.contains("bank_version = ?")),
                any(RowCallbackHandler.class),
                eq(userId),
                eq("A1"),
                eq("dts-a1-v2")
        );
        verify(jdbc).query(
                argThat((String sql) -> sql.contains("is_critical IS TRUE") && sql.contains("bank_version = ?")),
                any(RowMapper.class),
                eq(userId),
                eq("A1"),
                eq("dts-a1-v2")
        );
    }

    @Test
    void fallsBackToDefaultBankWhenPracticeUnavailable() {
        UUID userId = UUID.randomUUID();
        when(catalogClient.get("B2", "Bearer tok"))
                .thenThrow(BusinessException.of("PRACTICE_UNAVAILABLE", "down", org.springframework.http.HttpStatus.BAD_GATEWAY));

        ChapterOverview overview = service.getChapterOverview(userId, "B2", "Bearer tok");

        assertEquals("dts-2026-600-v1", overview.bankVersion());
        assertEquals(600, overview.totalQuestions());
    }

    @Test
    void rejectsMalformedLicenseClass() {
        UUID userId = UUID.randomUUID();
        assertThrows(BusinessException.class, () -> service.getChapterOverview(userId, "B2; DROP TABLE"));
    }

    @Test
    void returnsBookmarkedQuestionsGroupedByChapter() {
        UUID userId = UUID.randomUUID();
        LearningBankCatalogResponse catalog = new LearningBankCatalogResponse(
                "B",
                "dts-2026-600-v1",
                180,
                20,
                List.of(new LearningBankCatalogResponse.Chapter(1, "Chương 1", 180, 20))
        );
        when(catalogClient.get("B", "Bearer tok")).thenReturn(catalog);
        when(jdbc.query(
                argThat((String sql) -> sql != null && sql.contains("is_bookmarked IS TRUE")),
                any(RowMapper.class),
                eq(userId),
                eq("B"),
                eq("dts-2026-600-v1")
        )).thenReturn(List.of(
                new com.dts.progress.dto.response.LearnerProgressModels.BookmarkedQuestionItem(
                        12, 1, false, "A", true, "2026-12-09T02:00:00Z", "2026-12-09T01:55:00Z"
                ),
                new com.dts.progress.dto.response.LearnerProgressModels.BookmarkedQuestionItem(
                        45, 3, true, null, null, "2026-12-09T01:50:00Z", null
                )
        ));

        BookmarksOverview overview = service.getBookmarksOverview(userId, "b", "Bearer tok");

        assertEquals("B", overview.licenseClass());
        assertEquals(2, overview.totalBookmarkedQuestions());
        assertTrue(overview.hasBookmarkedQuestions());
        assertEquals(2, overview.byChapter().size());
        assertEquals(1, overview.byChapter().get(0).chapterId());
        assertEquals(1, overview.byChapter().get(0).count());
    }
}
