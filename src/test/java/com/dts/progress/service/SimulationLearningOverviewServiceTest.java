package com.dts.progress.service;

import com.dts.progress.dto.response.SimulationCatalogResponse;
import com.dts.progress.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SimulationLearningOverviewServiceTest {

    @Test
    void catalogDeserializesNameFieldFromPracticeAndFallsBackIfBlank() throws Exception {
        String json = """
                {
                  "bankVersion": "dts-simulation-120-mp4-v2",
                  "totalScenarios": 120,
                  "chapters": [
                    {"chapterId": 1, "name": "Chương 1: Đường phố", "totalScenarios": 29},
                    {"chapterId": 2, "name": null, "totalScenarios": 14}
                  ]
                }
                """;
        SimulationCatalogResponse parsed = new ObjectMapper().readValue(json, SimulationCatalogResponse.class);
        assertEquals("Chương 1: Đường phố", parsed.chapters().get(0).chapterName());
        assertNull(parsed.chapters().get(1).chapterName());

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SimulationCatalogClient client = mock(SimulationCatalogClient.class);
        when(client.get("B", null, "Bearer token")).thenReturn(parsed);

        SimulationLearningOverviewService service = new SimulationLearningOverviewService(jdbc, client);
        Map<String, Object> result = service.overview(UUID.randomUUID(), "B", null, "Bearer token");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> chapters = (List<Map<String, Object>>) result.get("chapters");
        assertEquals("Chương 1: Đường phố", chapters.get(0).get("chapterName"));
        assertNotNull(chapters.get(1).get("chapterName"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void overviewMatchesFrontendContractInvariants() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SimulationCatalogClient catalogClient = mock(SimulationCatalogClient.class);

        SimulationCatalogResponse catalog = new SimulationCatalogResponse(
                "B",
                "dts-simulation-120-video-v1",
                "scoring-v1",
                "a".repeat(64),
                true,
                120,
                List.of(
                        new SimulationCatalogResponse.Chapter(1, "Chương 1", 29),
                        new SimulationCatalogResponse.Chapter(2, "Chương 2", 14)
                )
        );
        when(catalogClient.get("B", null, "Bearer token")).thenReturn(catalog);

        Instant studiedAt = Instant.parse("2026-12-16T10:00:00Z");
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getInt("chapter_id")).thenReturn(1);
            when(rs.getInt("practiced")).thenReturn(5);
            when(rs.getInt("perfect")).thenReturn(3);
            when(rs.getInt("need_review")).thenReturn(2);
            when(rs.getInt("bookmarked")).thenReturn(4);
            when(rs.getTimestamp("last_studied_at")).thenReturn(Timestamp.from(studiedAt));
            handler.processRow(rs);
            return null;
        }).when(jdbc).query(contains("FROM user_simulation_progress"), any(RowCallbackHandler.class), any(), any());

        SimulationLearningOverviewService service = new SimulationLearningOverviewService(jdbc, catalogClient);
        Map<String, Object> result = service.overview(UUID.randomUUID(), "B", null, "Bearer token");

        assertEquals("dts-simulation-120-video-v1", result.get("bankVersion"));
        assertEquals("SIMULATION", result.get("module"));
        assertEquals(43, result.get("totalScenarios"));
        assertEquals(5, result.get("practicedScenarios"));
        assertEquals(3, result.get("perfectScenarios"));
        assertEquals(2, result.get("needReviewCount"));
        assertEquals(4, result.get("bookmarkedScenarios"));
        assertEquals(4, result.get("bookmarkCount"));

        List<Map<String, Object>> chapters = (List<Map<String, Object>>) result.get("chapters");
        assertEquals(2, chapters.size());
        Map<String, Object> ch1 = chapters.getFirst();
        assertEquals(1, ch1.get("chapterId"));
        assertEquals(5, ch1.get("practicedScenarios"));
        assertEquals("IN_PROGRESS", ch1.get("status"));
        Map<String, Object> nav = (Map<String, Object>) ch1.get("navigation");
        assertEquals("/practice/simulations/chapters/1", nav.get("path"));
        assertEquals("dts-simulation-120-video-v1", nav.get("bankVersion"));
    }

    @Test
    void invalidLicenseClassThrowsBadRequest() {
        SimulationLearningOverviewService service = new SimulationLearningOverviewService(mock(JdbcTemplate.class));
        assertThrows(BusinessException.class, () -> service.overview(UUID.randomUUID(), "A1", null, null));
    }

    @Test
    void outageWithoutCacheUsesV2ButExplicitHistoryKeepsItsBank() {
        SimulationCatalogClient client = mock(SimulationCatalogClient.class);
        when(client.get(anyString(), nullable(String.class), anyString()))
                .thenThrow(new IllegalStateException("offline"));
        var service = new SimulationLearningOverviewService(mock(JdbcTemplate.class), client);
        UUID user = UUID.randomUUID();
        var current = service.overview(user, "B", null, "Bearer test");
        assertEquals("dts-simulation-120-mp4-v2", current.get("bankVersion"));
        assertEquals(120, current.get("totalScenarios"));
        String legacy = "dts-simulation-120-video-v1";
        assertEquals(legacy, service.overview(user, "B", legacy, "Bearer test").get("bankVersion"));
    }
}
