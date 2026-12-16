package com.dts.progress.dto.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SimulationProgressSyncEvent(
        UUID eventId,
        String eventType,
        Integer schemaVersion,
        String source,
        Long eventSequence,
        UUID userId,
        String licenseClass,
        String bankVersion,
        String scoringVersion,
        String manifestSha256,
        UUID scenarioId,
        Integer scenarioNumber,
        Integer chapterId,
        Integer score,
        Boolean bookmarked,
        Instant occurredAt
) {
    public static final String TYPE_ATTEMPT_COMPLETED = "SIMULATION_ATTEMPT_COMPLETED";
    public static final String TYPE_BOOKMARK_CHANGED = "SIMULATION_BOOKMARK_CHANGED";

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BackfillItem(
            UUID userId,
            String bankVersion,
            UUID scenarioId,
            Integer scenarioNumber,
            Integer chapterId,
            String scoringVersion,
            String manifestSha256,
            String lastLicenseClass,
            Integer bestScore,
            Integer completedAttemptCount,
            Boolean bookmarked,
            Instant bookmarkedAt,
            Instant lastStudiedAt
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BackfillRequest(List<BackfillItem> items) {}
}
