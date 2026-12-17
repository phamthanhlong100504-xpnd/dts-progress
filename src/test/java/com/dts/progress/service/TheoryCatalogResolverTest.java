package com.dts.progress.service;

import com.dts.progress.dto.response.LearningBankCatalogResponse;
import com.dts.progress.dto.response.LearningBankCatalogResponse.Chapter;
import com.dts.progress.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import org.mockito.ArgumentCaptor;

import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TheoryCatalogResolverTest {
    private static final UUID USER = UUID.randomUUID();
    private static final String AUTH = "Bearer test";
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PracticeLearningBankClient practice = mock(PracticeLearningBankClient.class);
    private final TheoryCatalogResolver catalogs = new TheoryCatalogResolver(practice);
    private final LearnerStudyProgressService study = new LearnerStudyProgressService(jdbc, catalogs, practice);
    private final LearningOverviewService overview = new LearningOverviewService(jdbc, catalogs);

    private static BusinessException outage() {
        return BusinessException.of("PRACTICE_UNAVAILABLE", "down", HttpStatus.BAD_GATEWAY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"A1","A","B1","B","C1","C","D1","D2","D","BE","C1E","CE","D1E","D2E","DE"})
    void coldStartMatchesQuestionBankOnAllViews(String license) {
        when(practice.get(license, AUTH)).thenThrow(outage());
        int[] totals;
        int[] critical;
        switch (license) {
            case "A1", "A" -> {
                totals = new int[]{100, 10, 15, 0, 90, 35};
                critical = new int[]{20, 0, 0, 0, 0, 0};
            }
            case "B1" -> {
                totals = new int[]{110, 10, 15, 2, 128, 35};
                critical = new int[]{27, 0, 3, 0, 0, 0};
            }
            default -> {
                totals = new int[]{180, 25, 58, 37, 185, 115};
                critical = new int[]{47, 2, 11, 0, 0, 0};
            }
        }
        var snapshot = catalogs.read(license, AUTH);
        var chapters = study.getChapterOverview(USER, license.toLowerCase(), AUTH);
        var summary = overview.get(USER, license, AUTH);
        var points = study.getCriticalOverview(USER, license, AUTH);
        assertEquals(license, snapshot.licenseClass());
        assertEquals("dts-2026-600-v1", snapshot.bankVersion());
        assertEquals(snapshot.bankVersion(), chapters.bankVersion());
        assertEquals(snapshot.bankVersion(), summary.bankVersion());
        int count = 0;
        for (int i = 0; i < 6; i++) {
            if (totals[i] == 0) continue;
            Chapter row = snapshot.chapters().get(count);
            assertEquals(i + 1, row.chapterId());
            assertEquals(totals[i], row.totalQuestions());
            assertEquals(critical[i], row.criticalQuestions());
            assertEquals(i + 1, chapters.chapters().get(count).chapterId());
            assertEquals(i + 1, summary.chapters().get(count).chapterId());
            assertEquals(totals[i], chapters.chapters().get(count).totalQuestions());
            assertEquals(totals[i], summary.chapters().get(count).totalQuestions());
            count++;
        }
        assertEquals(count, chapters.chapters().size());
        assertEquals(count, summary.chapters().size());
        assertEquals(java.util.Arrays.stream(totals).sum(), chapters.totalQuestions());
        assertEquals(chapters.totalQuestions(), summary.overall().totalQuestions());
        assertEquals(java.util.Arrays.stream(critical).sum(), points.totalQuestions());
        assertEquals(points.totalQuestions(), summary.critical().totalQuestions());
    }

    @Test
    void halfOfA1RemainsHalfOnBothViews() throws Exception {
        when(practice.get("A1", AUTH)).thenThrow(outage());
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            int[] learned = {100, 10, 15};
            for (int i = 0; i < learned.length; i++) {
                ResultSet row = mock(ResultSet.class);
                when(row.getInt(1)).thenReturn(i + 1);
                when(row.getInt(2)).thenReturn(learned[i]);
                when(row.getInt("chapter_id")).thenReturn(i + 1);
                when(row.getInt("learned")).thenReturn(learned[i]);
                handler.processRow(row);
            }
            return null;
        }).when(jdbc).query(contains("FROM user_question_progress"), any(RowCallbackHandler.class),
                eq(USER), eq("A1"), eq("dts-2026-600-v1"));
        assertEquals(50.0, study.getChapterOverview(USER, "A1", AUTH).completionPercent());
        assertEquals(50, overview.get(USER, "A1", AUTH).overall().completionPercent());
    }

    @Test
    void chapterFiveIsNotFinishedAt115ButChapterSixIs() throws Exception {
        when(practice.get("B", AUTH)).thenThrow(outage());
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            for (int id : new int[]{5, 6}) {
                ResultSet row = mock(ResultSet.class);
                when(row.getInt(1)).thenReturn(id);
                when(row.getInt(2)).thenReturn(115);
                when(row.getInt("chapter_id")).thenReturn(id);
                when(row.getInt("learned")).thenReturn(115);
                handler.processRow(row);
            }
            return null;
        }).when(jdbc).query(contains("FROM user_question_progress"), any(RowCallbackHandler.class),
                eq(USER), eq("B"), eq("dts-2026-600-v1"));
        var detailed = study.getChapterOverview(USER, "B", AUTH).chapters();
        var summary = overview.get(USER, "B", AUTH).chapters();
        assertEquals(62.2, detailed.get(4).completionPercent());
        assertEquals("IN_PROGRESS", detailed.get(4).status());
        assertEquals("IN_PROGRESS", summary.get(4).status());
        assertEquals("COMPLETED", detailed.get(5).status());
        assertEquals("COMPLETED", summary.get(5).status());
    }

    @Test
    void freshCatalogIsSharedAndFallbackDoesNotDelayRecovery() {
        var live = new LearningBankCatalogResponse("A1", "new-bank", 22, 3,
                List.of(new Chapter(3, "Test", 22, 3)));
        when(practice.get("A1", AUTH)).thenThrow(outage()).thenReturn(live);
        assertEquals(250, study.getChapterOverview(USER, "A1", AUTH).totalQuestions());
        assertEquals("new-bank", overview.get(USER, "A1", AUTH).bankVersion());
        assertEquals(22, study.getChapterOverview(USER, "A1", AUTH).totalQuestions());
        assertEquals(3, study.getCriticalOverview(USER, "A1", AUTH).totalQuestions());
        study.saveChapterCursor(USER, "A1", 3, 10, AUTH);
        verify(jdbc).update(contains("INSERT INTO learning_cursors"), eq(USER), eq("A1"),
                eq("new-bank"), eq(3), eq(10), any());
        verify(practice, times(2)).get("A1", AUTH);
        assertEquals(300, study.getChapterOverview(USER, "B1").totalQuestions());
    }

    @Test
    void bookmarksAndAnswersUseTheVerifiedVersion() {
        var live = new LearningBankCatalogResponse("B1", "bank-3", 2, 0,
                List.of(new Chapter(4, "Test", 2, 0)));
        when(practice.get("B1", AUTH)).thenReturn(live);
        when(practice.checkAnswer("B1", "bank-3", 4, 1, "A", AUTH))
                .thenReturn(new PracticeLearningBankClient.AnswerCheck("B1", "bank-3", 4, 1,
                        "A", "A", true, false, "test"));
        study.setBookmark(USER, "B1", 4, 1, true, AUTH);
        study.recordChapterAnswer(USER, "B1", 4, 1, "A", AUTH);
        verify(practice).get("B1", AUTH);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, times(2)).update(contains("INSERT INTO user_question_progress"), arguments.capture());
        for (Object[] args : arguments.getAllValues()) {
            assertEquals(USER, args[0]);
            assertEquals("B1", args[1]);
            assertEquals("bank-3", args[2]);
        }
    }

    @Test
    void expiredCatalogStaysReadableButCannotAuthorizeWrites() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.EPOCH, Instant.EPOCH.plusSeconds(300));
        var resolver = new TheoryCatalogResolver(practice, clock);
        var live = new LearningBankCatalogResponse("A", "bank-2", 1, 0,
                List.of(new Chapter(2, "Test", 1, 0)));
        when(practice.get("A", AUTH)).thenReturn(live).thenThrow(outage());
        assertEquals(live, resolver.read("A", AUTH));
        assertEquals(live, resolver.read("A", AUTH));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                assertThrows(BusinessException.class, () -> resolver.bankForWrite("A", AUTH)).getStatus());
        verify(practice, times(3)).get("A", AUTH);
    }

    @Test
    void coldStartNeverWritesAnAssumedBank() {
        when(practice.get("B1", AUTH)).thenThrow(outage());
        assertThrows(BusinessException.class, () -> study.saveChapterCursor(USER, "B1", 1, 3, AUTH));
        assertThrows(BusinessException.class, () -> study.setBookmark(USER, "B1", 1, 3, true, AUTH));
        assertThrows(BusinessException.class, () ->
                study.recordChapterAnswer(USER, "B1", 1, 3, "A", AUTH));
        verifyNoInteractions(jdbc);
    }

    @Test
    void invalidCatalogIsNotCachedOrUsedForWrites() {
        var row = new Chapter(1, "Test", 1, 0);
        when(practice.get("B", AUTH)).thenReturn(
                new LearningBankCatalogResponse("B1", "v2", 1, 0, List.of(row)),
                new LearningBankCatalogResponse("B", "v3", 2, 0, List.of(row, row)),
                new LearningBankCatalogResponse("B", "v4", 2, 0, List.of(row)));
        assertEquals(600, catalogs.read("B", AUTH).totalQuestions());
        assertEquals(600, catalogs.read("B", AUTH).totalQuestions());
        assertThrows(BusinessException.class, () -> catalogs.bankForWrite("B", AUTH));
    }

    @ParameterizedTest
    @EnumSource(value = HttpStatus.class, names = {"BAD_REQUEST", "UNAUTHORIZED", "FORBIDDEN"})
    void neverMasksClientErrors(HttpStatus status) {
        when(practice.get("B", AUTH)).thenThrow(BusinessException.of("REJECTED", "test", status));
        assertEquals(status, assertThrows(BusinessException.class, () -> catalogs.read("B", AUTH)).getStatus());
        assertEquals(status, assertThrows(BusinessException.class, () -> catalogs.bankForWrite("B", AUTH)).getStatus());
    }

    @Test
    void unknownLicenseHasNoDefaultTotals() {
        when(practice.get("ZZ", AUTH)).thenThrow(outage());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                assertThrows(BusinessException.class, () -> study.getChapterOverview(USER, "ZZ", AUTH)).getStatus());
        verifyNoInteractions(jdbc);
    }
}
