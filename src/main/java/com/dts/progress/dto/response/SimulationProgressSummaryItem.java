package com.dts.progress.dto.response;

import java.time.Instant;
import java.util.UUID;

public record SimulationProgressSummaryItem(
        UUID scenarioId,
        int scenarioNumber,
        int chapterId,
        String scoringVersion,
        String manifestSha256,
        Integer bestScore,
        int completedAttemptCount,
        boolean needsReview,
        boolean bookmarked,
        Instant bookmarkedAt,
        Instant lastStudiedAt
) {}
