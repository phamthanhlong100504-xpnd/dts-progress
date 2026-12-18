package com.dts.progress.service;

import com.dts.progress.dto.event.SimulationProgressSyncEvent;
import com.dts.progress.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SimulationProgressProjectionServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SimulationProgressProjectionService service = new SimulationProgressProjectionService(jdbc);

    @Test
    void duplicateEventIdIsIgnoredIdempotently() {
        when(jdbc.update(contains("INSERT INTO progress_event_inbox"),
                any(), any(), any(), any(), any(), any(), any())).thenReturn(0);

        service.apply(completedEvent(4));

        verify(jdbc, times(1)).update(contains("INSERT INTO progress_event_inbox"),
                any(), any(), any(), any(), any(), any(), any());
        verify(jdbc, never()).update(contains("INSERT INTO user_simulation_progress"), any(Object[].class));
    }

    @Test
    void completedEventWritesInboxAndUpsertsUserSimulationProgress() {
        when(jdbc.update(contains("INSERT INTO progress_event_inbox"),
                any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        when(jdbc.update(contains("INSERT INTO user_simulation_progress"), any(Object[].class))).thenReturn(1);

        service.apply(completedEvent(4));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).update(sqlCaptor.capture(), any(Object[].class));
        assertTrue(sqlCaptor.getAllValues().get(0).contains("progress_event_inbox"));
        assertTrue(sqlCaptor.getAllValues().get(1).contains("user_simulation_progress"));
        assertTrue(sqlCaptor.getAllValues().get(1).contains("GREATEST(user_simulation_progress.best_score"));
    }

    @Test
    void bookmarkEventUpsertsBookmarkVersionSafely() {
        when(jdbc.update(contains("INSERT INTO progress_event_inbox"),
                any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        when(jdbc.update(contains("INSERT INTO user_simulation_progress"), any(Object[].class))).thenReturn(1);

        SimulationProgressSyncEvent event = new SimulationProgressSyncEvent(
                UUID.randomUUID(),
                SimulationProgressSyncEvent.TYPE_BOOKMARK_CHANGED,
                1,
                "dts-practice",
                200L,
                UUID.randomUUID(),
                "B",
                "dts-simulation-120-video-v1",
                "v1",
                "a".repeat(64),
                UUID.randomUUID(),
                12,
                1,
                null,
                true,
                Instant.now()
        );
        service.apply(event);

        verify(jdbc).update(contains("bookmark_version"), any(Object[].class));
    }

    @Test
    void invalidEventIsRejectedBeforeDatabaseAccess() {
        SimulationProgressSyncEvent badScore = completedEvent(6);
        assertThrows(BusinessException.class, () -> service.apply(badScore));
        verifyNoInteractions(jdbc);
    }

    @Test
    void backfillUpsertsItemsIdempotently() {
        when(jdbc.update(contains("INSERT INTO user_simulation_progress"), any(Object[].class))).thenReturn(1);

        SimulationProgressSyncEvent.BackfillItem item = new SimulationProgressSyncEvent.BackfillItem(
                UUID.randomUUID(),
                "dts-simulation-120-video-v1",
                UUID.randomUUID(),
                5,
                1,
                "scoring-v1",
                "b".repeat(64),
                "B",
                5,
                2,
                true,
                Instant.now(),
                Instant.now()
        );
        int applied = service.applyBackfill(List.of(item));
        assertEquals(1, applied);
        verify(jdbc).update(contains("ON CONFLICT (user_id, bank_version, scenario_id)"), any(Object[].class));
    }

    private static SimulationProgressSyncEvent completedEvent(int score) {
        return new SimulationProgressSyncEvent(
                UUID.randomUUID(),
                SimulationProgressSyncEvent.TYPE_ATTEMPT_COMPLETED,
                1,
                "dts-practice",
                100L,
                UUID.randomUUID(),
                "B",
                "dts-simulation-120-video-v1",
                "scoring-v1",
                "a".repeat(64),
                UUID.randomUUID(),
                10,
                1,
                score,
                null,
                Instant.now()
        );
    }

    @Test
    void rejectOtherBankAndIncompleteScopesBeforeAnyWrite() {
        var id = UUID.randomUUID();
        var legacy = new SimulationProgressProjectionService.Snapshot(id,
                "dts-simulation-120-video-v1", System.currentTimeMillis()*1000, 0, List.of(), null);
        var partial = new SimulationProgressProjectionService.Snapshot(id,
                SimulationProgressProjectionService.MP4, System.currentTimeMillis()*1000, 1, List.of(), null);
        assertThrows(BusinessException.class, () -> service.applySnapshot(legacy));
        assertThrows(BusinessException.class, () -> service.applySnapshot(partial));
        verifyNoInteractions(jdbc);
    }

    @Test
    void mp4DelayedIncrementCannotDoubleCountAReconciledAttempt() {
        var e = completedEvent(4);
        var mp4 = new SimulationProgressSyncEvent(e.eventId(), e.eventType(), 1, e.source(), e.eventSequence(),
                e.userId(), "B", SimulationProgressProjectionService.MP4, e.scoringVersion(), e.manifestSha256(),
                e.scenarioId(), e.scenarioNumber(), e.chapterId(), 4, null, e.occurredAt());
        when(jdbc.queryForObject(contains("SELECT EXISTS"), eq(Boolean.class),
                any(), eq(mp4.bankVersion()), eq(mp4.userId()), any())).thenReturn(true);
        service.apply(mp4);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }
}
