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
import java.util.Objects;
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

    private int recordEvent(SimulationProgressSyncEvent event, String normalizedLicense) {
        return jdbcTemplate.update("""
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
    }

    // Only MP4 v2 is owned by this protocol. The entire user/bank is one consistent read.
    static final String MP4 = "dts-simulation-120-mp4-v2";
    private static final String RECEIPT = "SIMULATION_V2_SNAPSHOT";

    public record Snapshot(UUID userId, String bankVersion, long revision, int size,
                           List<SimulationProgressSyncEvent.BackfillItem> items,
                           SimulationProgressSyncEvent event) {}

    private static UUID receiptId(UUID user) {
        return UUID.nameUUIDFromBytes((MP4 + "/" + user).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    // Old and new Practice pods may overlap during rollout. Serialize the handover per learner.
    private void lockScope(UUID user) {
        jdbcTemplate.queryForObject("SELECT pg_advisory_xact_lock(?)",
                (rs, n) -> true, receiptId(user).getMostSignificantBits());
    }

    private boolean ownedBySnapshot(UUID user, String bank) {
        if (!MP4.equals(bank.trim())) return false;
        lockScope(user);
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM progress_event_inbox
                 WHERE event_id=? AND bank_version=? AND user_id=? AND event_type=?)
                """, Boolean.class, receiptId(user), MP4, user, RECEIPT));
    }

    // Recovery also needs scopes whose last local bookmark was removed before a restart.
    @Transactional(readOnly = true)
    public List<UUID> markedUsers(UUID after) {
        return jdbcTemplate.queryForList("""
                SELECT DISTINCT user_id FROM user_simulation_progress
                 WHERE bank_version=? AND is_bookmarked
                   AND (CAST(? AS uuid) IS NULL OR user_id > ?)
                 ORDER BY user_id LIMIT 200
                """, UUID.class, MP4, after, after);
    }

    @Transactional
    public boolean applySnapshot(Snapshot s) {
        if (s == null || !MP4.equals(s.bankVersion()) || s.userId() == null || s.items() == null
                || s.size() != s.items().size() || s.size() > 120
                || s.revision() < 1_000_000_000_000_000L
                || s.revision() > (System.currentTimeMillis() + 300_000L) * 1000L) {
            throw BusinessException.badRequest("Invalid MP4 v2 progress snapshot");
        }
        Set<UUID> ids = new java.util.HashSet<>();
        Set<Integer> numbers = new java.util.HashSet<>();
        for (var item : s.items()) {
            validateBackfillItem(item);
            Integer count = item.completedAttemptCount();
            if (!s.userId().equals(item.userId()) || !MP4.equals(item.bankVersion())
                    || !ids.add(item.scenarioId()) || !numbers.add(item.scenarioNumber())
                    || count == null || (count > 0) != (item.bestScore() != null)
                    || (count > 0) != (item.lastStudiedAt() != null)
                    || item.bookmarked() == null || item.bookmarked() != (item.bookmarkedAt() != null)
                    || (count == 0 && !item.bookmarked())) {
                throw BusinessException.badRequest("Inconsistent MP4 v2 scenario");
            }
        }
        var e = s.event();
        if (e != null) {
            validate(e);
            if (!MP4.equals(e.bankVersion()) || !s.userId().equals(e.userId())) {
                throw BusinessException.badRequest("Event outside snapshot");
            }
        }
        lockScope(s.userId());
        // A single stable inbox key fences even an empty snapshot after the last unbookmark.
        int claimed = jdbcTemplate.update("""
                INSERT INTO progress_event_inbox AS i
                    (event_id, event_sequence, user_id, bank_version, event_type)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (event_id) DO UPDATE SET
                    event_sequence=EXCLUDED.event_sequence, received_at=now()
                WHERE i.user_id=EXCLUDED.user_id AND i.bank_version=EXCLUDED.bank_version
                  AND i.event_type=EXCLUDED.event_type AND i.event_sequence < EXCLUDED.event_sequence
                """, receiptId(s.userId()), s.revision(), s.userId(), MP4, RECEIPT);
        if (claimed == 0) return false;
        if (e != null) recordEvent(e, normalizeLicense(e.licenseClass()));

        // Completed attempts are retained at source. Refuse incomplete reads instead of erasing history.
        var current = listUserProgress(s.userId(), MP4);
        var prior = new java.util.HashMap<UUID, SimulationProgressSummaryItem>();
        for (var old : current) {
            prior.put(old.scenarioId(), old);
            if (ids.contains(old.scenarioId())) continue;
            if (old.completedAttemptCount() > 0 || old.bestScore() != null) {
                throw BusinessException.badRequest("Missing completed scenario in MP4 snapshot");
            }
            if (old.bookmarked()) {
                jdbcTemplate.update("""
                    UPDATE user_simulation_progress SET is_bookmarked=false, bookmarked_at=NULL,
                        bookmark_version=?, updated_at=now()
                    WHERE user_id=? AND bank_version=? AND scenario_id=? AND is_bookmarked
                    """, s.revision(), s.userId(), MP4, old.scenarioId());
            }
        }
        for (var item : s.items()) {
            var old = prior.get(item.scenarioId());
            if (old != null && ((old.bestScore() != null && (item.bestScore() == null
                    || old.bestScore() > item.bestScore())) || (old.lastStudiedAt() != null
                    && (item.lastStudiedAt() == null || old.lastStudiedAt().isAfter(item.lastStudiedAt()))))) {
                throw BusinessException.badRequest("Older completed scenario in MP4 snapshot");
            }
            if (old == null || !sameProgress(old, item)) writeScenario(item, s.revision());
        }
        return true;
    }

    // A history sweep should not issue 120 upserts when nothing changed.
    private static boolean sameProgress(SimulationProgressSummaryItem old, SimulationProgressSyncEvent.BackfillItem i) {
        return old.scenarioNumber() == i.scenarioNumber() && old.chapterId() == i.chapterId()
                && Objects.equals(old.scoringVersion(), i.scoringVersion())
                && Objects.equals(old.manifestSha256(), i.manifestSha256())
                && Objects.equals(old.bestScore(), i.bestScore())
                && old.completedAttemptCount() == i.completedAttemptCount()
                && old.needsReview() == (i.bestScore() != null && i.bestScore() < 5)
                && old.bookmarked() == i.bookmarked()
                && Objects.equals(old.bookmarkedAt(), i.bookmarkedAt())
                && Objects.equals(old.lastStudiedAt(), i.lastStudiedAt());
    }

    private void writeScenario(SimulationProgressSyncEvent.BackfillItem i, long revision) {
        jdbcTemplate.update("""
            INSERT INTO user_simulation_progress AS p (
                user_id,bank_version,scenario_id,scenario_number,chapter_id,scoring_version,manifest_sha256,
                last_license_class,best_score,completed_attempt_count,needs_review,is_bookmarked,
                bookmarked_at,last_studied_at,progress_version,bookmark_version)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            ON CONFLICT (user_id,bank_version,scenario_id) DO UPDATE SET
                scenario_number=excluded.scenario_number, chapter_id=excluded.chapter_id,
                scoring_version=excluded.scoring_version, manifest_sha256=excluded.manifest_sha256,
                last_license_class=coalesce(excluded.last_license_class,p.last_license_class),
                best_score=excluded.best_score, completed_attempt_count=excluded.completed_attempt_count,
                needs_review=excluded.needs_review, is_bookmarked=excluded.is_bookmarked,
                bookmarked_at=excluded.bookmarked_at,last_studied_at=excluded.last_studied_at,
                progress_version=excluded.progress_version, bookmark_version=excluded.bookmark_version,updated_at=now()
            WHERE (p.scenario_number,p.chapter_id,p.scoring_version,p.manifest_sha256,p.last_license_class,
                   p.best_score,p.completed_attempt_count,p.needs_review,p.is_bookmarked,p.bookmarked_at,p.last_studied_at)
              IS DISTINCT FROM
                  (excluded.scenario_number,excluded.chapter_id,excluded.scoring_version,excluded.manifest_sha256,
                   coalesce(excluded.last_license_class,p.last_license_class),excluded.best_score,
                   excluded.completed_attempt_count,excluded.needs_review,excluded.is_bookmarked,
                   excluded.bookmarked_at,excluded.last_studied_at)
            """, i.userId(), MP4, i.scenarioId(), i.scenarioNumber(), i.chapterId(), i.scoringVersion(),
                i.manifestSha256(), normalizeLicense(i.lastLicenseClass()), i.bestScore(), i.completedAttemptCount(),
                i.bestScore() != null && i.bestScore() < 5, i.bookmarked(),
                i.bookmarkedAt() == null ? null : Timestamp.from(i.bookmarkedAt()),
                i.lastStudiedAt() == null ? null : Timestamp.from(i.lastStudiedAt()), revision, revision);
    }

    @Transactional
    public void apply(SimulationProgressSyncEvent event) {
        validate(event);

        String normalizedLicense = normalizeLicense(event.licenseClass());
        if (ownedBySnapshot(event.userId(), event.bankVersion())) return;
        int inserted = recordEvent(event, normalizedLicense);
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
            if (ownedBySnapshot(item.userId(), item.bankVersion())) continue;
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
