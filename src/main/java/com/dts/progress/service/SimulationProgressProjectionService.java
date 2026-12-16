package com.dts.progress.service;

import com.dts.progress.dto.event.SimulationProgressSyncEvent;
import com.dts.progress.dto.response.SimulationProgressSummaryItem;
import com.dts.progress.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SimulationProgressProjectionService {

    private static final Set<String> ALLOWED_EVENT_TYPES = Set.of(
            SimulationProgressSyncEvent.TYPE_ATTEMPT_COMPLETED,
            SimulationProgressSyncEvent.TYPE_BOOKMARK_CHANGED
    );

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public void apply(SimulationProgressSyncEvent event) {
        validate(event);

        String normalizedLicense = normalizeLicense(event.licenseClass());
        int inserted = jdbcTemplate.update("""
                INSERT INTO progress_event_inbox (
                    event_id, event_sequence, user_id, license_class,
                    bank_version, question_id, event_type, scenario_id
                ) VALUES (?, ?, ?, ?, ?, NULL, ?, ?)
                ON CONFLICT (event_id) DO NOTHING
                """,
                event.eventId(),
                event.eventSequence(),
                event.userId(),
                normalizedLicense,
                event.bankVersion().trim(),
                event.eventType(),
                event.scenarioId());

        if (inserted == 0) {
            return;
        }

        OffsetDateTime occurredAt = event.occurredAt().atOffset(ZoneOffset.UTC);

        if (SimulationProgressSyncEvent.TYPE_ATTEMPT_COMPLETED.equals(event.eventType())) {
            applyCompletedAttempt(event, normalizedLicense, occurredAt);
        } else {
            applyBookmarkChange(event, normalizedLicense, occurredAt);
        }
    }

    @Transactional
    public int applyBackfill(List<SimulationProgressSyncEvent.BackfillItem> items) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        int applied = 0;
        for (SimulationProgressSyncEvent.BackfillItem item : items) {
            validateBackfillItem(item);
            int completedCount = item.completedAttemptCount() != null ? item.completedAttemptCount() : 0;
            Integer bestScore = item.bestScore();
            boolean hasCompleted = completedCount > 0 && bestScore != null;
            boolean needsReview = hasCompleted && bestScore < 5;
            boolean bookmarked = Boolean.TRUE.equals(item.bookmarked());
            OffsetDateTime bookmarkedAt = bookmarked && item.bookmarkedAt() != null
                    ? item.bookmarkedAt().atOffset(ZoneOffset.UTC)
                    : (bookmarked ? OffsetDateTime.now(ZoneOffset.UTC) : null);
            OffsetDateTime lastStudiedAt = item.lastStudiedAt() != null
                    ? item.lastStudiedAt().atOffset(ZoneOffset.UTC)
                    : null;
            String normalizedLicense = normalizeLicense(item.lastLicenseClass());
            long version = Instant.now().toEpochMilli();

            jdbcTemplate.update("""
                    INSERT INTO user_simulation_progress (
                        user_id, bank_version, scenario_id, scenario_number, chapter_id,
                        scoring_version, manifest_sha256, last_license_class,
                        best_score, completed_attempt_count, needs_review,
                        is_bookmarked, bookmarked_at, last_studied_at,
                        progress_version, bookmark_version, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                    ON CONFLICT (user_id, bank_version, scenario_id)
                    DO UPDATE SET
                        scenario_number = EXCLUDED.scenario_number,
                        chapter_id = EXCLUDED.chapter_id,
                        scoring_version = COALESCE(EXCLUDED.scoring_version, user_simulation_progress.scoring_version),
                        manifest_sha256 = COALESCE(EXCLUDED.manifest_sha256, user_simulation_progress.manifest_sha256),
                        last_license_class = COALESCE(EXCLUDED.last_license_class, user_simulation_progress.last_license_class),
                        best_score = CASE
                            WHEN EXCLUDED.best_score IS NULL THEN user_simulation_progress.best_score
                            WHEN user_simulation_progress.best_score IS NULL THEN EXCLUDED.best_score
                            ELSE GREATEST(user_simulation_progress.best_score, EXCLUDED.best_score)
                        END,
                        completed_attempt_count = GREATEST(
                            user_simulation_progress.completed_attempt_count,
                            EXCLUDED.completed_attempt_count
                        ),
                        needs_review = CASE
                            WHEN COALESCE(
                                GREATEST(user_simulation_progress.best_score, EXCLUDED.best_score),
                                EXCLUDED.best_score,
                                user_simulation_progress.best_score
                            ) IS NULL THEN FALSE
                            ELSE COALESCE(
                                GREATEST(user_simulation_progress.best_score, EXCLUDED.best_score),
                                EXCLUDED.best_score,
                                user_simulation_progress.best_score
                            ) < 5
                        END,
                        is_bookmarked = CASE
                            WHEN EXCLUDED.bookmark_version >= user_simulation_progress.bookmark_version
                            THEN EXCLUDED.is_bookmarked
                            ELSE user_simulation_progress.is_bookmarked
                        END,
                        bookmarked_at = CASE
                            WHEN EXCLUDED.bookmark_version >= user_simulation_progress.bookmark_version
                            THEN EXCLUDED.bookmarked_at
                            ELSE user_simulation_progress.bookmarked_at
                        END,
                        last_studied_at = COALESCE(
                            GREATEST(user_simulation_progress.last_studied_at, EXCLUDED.last_studied_at),
                            EXCLUDED.last_studied_at,
                            user_simulation_progress.last_studied_at
                        ),
                        progress_version = GREATEST(user_simulation_progress.progress_version, EXCLUDED.progress_version),
                        bookmark_version = GREATEST(user_simulation_progress.bookmark_version, EXCLUDED.bookmark_version),
                        updated_at = NOW()
                    """,
                    item.userId(),
                    item.bankVersion().trim(),
                    item.scenarioId(),
                    item.scenarioNumber(),
                    item.chapterId(),
                    trimOrNull(item.scoringVersion()),
                    trimOrNull(item.manifestSha256()),
                    normalizedLicense,
                    bestScore,
                    completedCount,
                    needsReview,
                    bookmarked,
                    bookmarkedAt,
                    lastStudiedAt,
                    hasCompleted ? version : 0L,
                    version);
            applied++;
        }
        return applied;
    }

    @Transactional(readOnly = true)
    public List<SimulationProgressSummaryItem> listUserProgress(UUID userId, String bankVersion) {
        if (userId == null) {
            throw BusinessException.badRequest("userId is required");
        }
        if (bankVersion == null || bankVersion.isBlank() || bankVersion.length() > 96) {
            throw BusinessException.badRequest("bankVersion is required");
        }
        return jdbcTemplate.query("""
                SELECT scenario_id, scenario_number, chapter_id,
                       scoring_version, manifest_sha256,
                       best_score, completed_attempt_count, needs_review,
                       is_bookmarked, bookmarked_at, last_studied_at
                FROM user_simulation_progress
                WHERE user_id = ?
                  AND bank_version = ?
                ORDER BY scenario_number ASC
                """,
                (rs, rowNum) -> {
                    Timestamp bookmarkedTs = rs.getTimestamp("bookmarked_at");
                    Timestamp studiedTs = rs.getTimestamp("last_studied_at");
                    return new SimulationProgressSummaryItem(
                            rs.getObject("scenario_id", UUID.class),
                            rs.getInt("scenario_number"),
                            rs.getInt("chapter_id"),
                            rs.getString("scoring_version"),
                            rs.getString("manifest_sha256"),
                            rs.getObject("best_score") != null ? rs.getInt("best_score") : null,
                            rs.getInt("completed_attempt_count"),
                            rs.getBoolean("needs_review"),
                            rs.getBoolean("is_bookmarked"),
                            bookmarkedTs != null ? bookmarkedTs.toInstant() : null,
                            studiedTs != null ? studiedTs.toInstant() : null
                    );
                },
                userId, bankVersion.trim());
    }

    private void applyCompletedAttempt(
            SimulationProgressSyncEvent event,
            String normalizedLicense,
            OffsetDateTime occurredAt
    ) {
        int score = event.score();
        boolean needsReview = score < 5;
        String scoringVersion = trimOrNull(event.scoringVersion());
        String manifestSha256 = trimOrNull(event.manifestSha256());

        jdbcTemplate.update("""
                INSERT INTO user_simulation_progress (
                    user_id, bank_version, scenario_id, scenario_number, chapter_id,
                    scoring_version, manifest_sha256, last_license_class,
                    best_score, completed_attempt_count, needs_review,
                    is_bookmarked, bookmarked_at, last_studied_at,
                    progress_version, bookmark_version, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, FALSE, NULL, ?, ?, 0, NOW())
                ON CONFLICT (user_id, bank_version, scenario_id)
                DO UPDATE SET
                    scenario_number = EXCLUDED.scenario_number,
                    chapter_id = EXCLUDED.chapter_id,
                    scoring_version = COALESCE(EXCLUDED.scoring_version, user_simulation_progress.scoring_version),
                    manifest_sha256 = COALESCE(EXCLUDED.manifest_sha256, user_simulation_progress.manifest_sha256),
                    last_license_class = COALESCE(EXCLUDED.last_license_class, user_simulation_progress.last_license_class),
                    best_score = CASE
                        WHEN user_simulation_progress.best_score IS NULL THEN EXCLUDED.best_score
                        ELSE GREATEST(user_simulation_progress.best_score, EXCLUDED.best_score)
                    END,
                    completed_attempt_count = user_simulation_progress.completed_attempt_count + 1,
                    needs_review = CASE
                        WHEN user_simulation_progress.best_score IS NULL THEN EXCLUDED.best_score < 5
                        ELSE GREATEST(user_simulation_progress.best_score, EXCLUDED.best_score) < 5
                    END,
                    last_studied_at = COALESCE(
                        GREATEST(user_simulation_progress.last_studied_at, EXCLUDED.last_studied_at),
                        EXCLUDED.last_studied_at
                    ),
                    progress_version = GREATEST(user_simulation_progress.progress_version, EXCLUDED.progress_version),
                    updated_at = NOW()
                """,
                event.userId(),
                event.bankVersion().trim(),
                event.scenarioId(),
                event.scenarioNumber(),
                event.chapterId(),
                scoringVersion,
                manifestSha256,
                normalizedLicense,
                score,
                needsReview,
                occurredAt,
                event.eventSequence());
    }

    private void applyBookmarkChange(
            SimulationProgressSyncEvent event,
            String normalizedLicense,
            OffsetDateTime occurredAt
    ) {
        boolean bookmarked = Boolean.TRUE.equals(event.bookmarked());
        OffsetDateTime bookmarkedAt = bookmarked ? occurredAt : null;

        jdbcTemplate.update("""
                INSERT INTO user_simulation_progress (
                    user_id, bank_version, scenario_id, scenario_number, chapter_id,
                    scoring_version, manifest_sha256, last_license_class,
                    best_score, completed_attempt_count, needs_review,
                    is_bookmarked, bookmarked_at, last_studied_at,
                    progress_version, bookmark_version, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, 0, FALSE, ?, ?, NULL, 0, ?, NOW())
                ON CONFLICT (user_id, bank_version, scenario_id)
                DO UPDATE SET
                    scenario_number = EXCLUDED.scenario_number,
                    chapter_id = EXCLUDED.chapter_id,
                    scoring_version = COALESCE(user_simulation_progress.scoring_version, EXCLUDED.scoring_version),
                    manifest_sha256 = COALESCE(user_simulation_progress.manifest_sha256, EXCLUDED.manifest_sha256),
                    last_license_class = COALESCE(user_simulation_progress.last_license_class, EXCLUDED.last_license_class),
                    is_bookmarked = CASE
                        WHEN EXCLUDED.bookmark_version >= user_simulation_progress.bookmark_version
                        THEN EXCLUDED.is_bookmarked
                        ELSE user_simulation_progress.is_bookmarked
                    END,
                    bookmarked_at = CASE
                        WHEN EXCLUDED.bookmark_version >= user_simulation_progress.bookmark_version
                        THEN EXCLUDED.bookmarked_at
                        ELSE user_simulation_progress.bookmarked_at
                    END,
                    bookmark_version = GREATEST(user_simulation_progress.bookmark_version, EXCLUDED.bookmark_version),
                    updated_at = NOW()
                """,
                event.userId(),
                event.bankVersion().trim(),
                event.scenarioId(),
                event.scenarioNumber(),
                event.chapterId(),
                trimOrNull(event.scoringVersion()),
                trimOrNull(event.manifestSha256()),
                normalizedLicense,
                bookmarked,
                bookmarkedAt,
                event.eventSequence());
    }

    private static void validate(SimulationProgressSyncEvent event) {
        if (event == null || event.eventId() == null) {
            throw BusinessException.badRequest("eventId is required");
        }
        if (event.eventType() == null || !ALLOWED_EVENT_TYPES.contains(event.eventType())) {
            throw BusinessException.badRequest("Unsupported simulation eventType");
        }
        if (event.schemaVersion() == null || event.schemaVersion() != 1) {
            throw BusinessException.badRequest("Unsupported schemaVersion");
        }
        if (!"dts-practice".equals(event.source())) {
            throw BusinessException.badRequest("Unsupported simulation event source");
        }
        if (event.eventSequence() == null || event.eventSequence() <= 0) {
            throw BusinessException.badRequest("Positive eventSequence is required");
        }
        if (event.userId() == null || event.scenarioId() == null || event.occurredAt() == null) {
            throw BusinessException.badRequest("userId, scenarioId, and occurredAt are required");
        }
        if (event.bankVersion() == null || event.bankVersion().isBlank() || event.bankVersion().length() > 96) {
            throw BusinessException.badRequest("bankVersion is required");
        }
        if (event.scenarioNumber() == null || event.scenarioNumber() < 1 || event.scenarioNumber() > 120) {
            throw BusinessException.badRequest("scenarioNumber must be between 1 and 120");
        }
        if (event.chapterId() == null || event.chapterId() < 1 || event.chapterId() > 6) {
            throw BusinessException.badRequest("chapterId must be between 1 and 6");
        }
        if (SimulationProgressSyncEvent.TYPE_ATTEMPT_COMPLETED.equals(event.eventType())) {
            if (event.score() == null || event.score() < 0 || event.score() > 5) {
                throw BusinessException.badRequest("score must be between 0 and 5");
            }
        } else if (event.bookmarked() == null) {
            throw BusinessException.badRequest("bookmarked is required for bookmark event");
        }
    }

    private static void validateBackfillItem(SimulationProgressSyncEvent.BackfillItem item) {
        if (item == null || item.userId() == null || item.scenarioId() == null) {
            throw BusinessException.badRequest("Backfill item requires userId and scenarioId");
        }
        if (item.bankVersion() == null || item.bankVersion().isBlank() || item.bankVersion().length() > 96) {
            throw BusinessException.badRequest("Backfill item requires valid bankVersion");
        }
        if (item.scenarioNumber() == null || item.scenarioNumber() < 1 || item.scenarioNumber() > 120) {
            throw BusinessException.badRequest("Backfill item requires scenarioNumber 1..120");
        }
        if (item.chapterId() == null || item.chapterId() < 1 || item.chapterId() > 6) {
            throw BusinessException.badRequest("Backfill item requires chapterId 1..6");
        }
        if (item.bestScore() != null && (item.bestScore() < 0 || item.bestScore() > 5)) {
            throw BusinessException.badRequest("Backfill item bestScore must be 0..5");
        }
        if (item.completedAttemptCount() != null && item.completedAttemptCount() < 0) {
            throw BusinessException.badRequest("Backfill item completedAttemptCount must be >= 0");
        }
    }

    private static String normalizeLicense(String license) {
        if (license == null || license.isBlank()) {
            return null;
        }
        String trimmed = license.trim().toUpperCase(Locale.ROOT);
        return trimmed.length() > 16 ? trimmed.substring(0, 16) : trimmed;
    }

    private static String trimOrNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
