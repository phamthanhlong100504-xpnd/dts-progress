package com.dts.progress.service;

import com.dts.progress.dto.response.SimulationCatalogResponse;
import com.dts.progress.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class SimulationLearningOverviewService {

    private static final String DEFAULT_BANK_VERSION = SimulationProgressProjectionService.MP4;
    private static final Duration CATALOG_CACHE_TTL = Duration.ofMinutes(5);
    private static final Set<String> SIMULATION_LICENSES = Set.of(
            "B", "B1", "B2", "C1", "C", "D1", "D2", "D", "BE", "C1E", "CE", "D1E", "D2E", "DE"
    );
    private static final List<SimulationCatalogResponse.Chapter> DEFAULT_CHAPTERS = List.of(
            new SimulationCatalogResponse.Chapter(1, "Chương 1: Giao thông trên đường phố", 29),
            new SimulationCatalogResponse.Chapter(2, "Chương 2: Giao thông trên đường nông thôn", 14),
            new SimulationCatalogResponse.Chapter(3, "Chương 3: Giao thông trên đường cao tốc", 20),
            new SimulationCatalogResponse.Chapter(4, "Chương 4: Giao thông trên đường núi", 10),
            new SimulationCatalogResponse.Chapter(5, "Chương 5: Giao thông trên đường quốc lộ", 17),
            new SimulationCatalogResponse.Chapter(6, "Chương 6: Các tình huống mô phỏng tai nạn giao thông thực tế", 30)
    );

    private final JdbcTemplate jdbcTemplate;
    private final SimulationCatalogClient catalogClient;
    private final Map<String, CachedCatalog> catalogCache = new ConcurrentHashMap<>();

    @Autowired
    public SimulationLearningOverviewService(
            JdbcTemplate jdbcTemplate,
            SimulationCatalogClient catalogClient
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.catalogClient = catalogClient;
    }

    public SimulationLearningOverviewService(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, null);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> overview(
            UUID userId,
            String licenseClass,
            String bankVersion,
            String authorization
    ) {
        if (userId == null) {
            throw BusinessException.badRequest("userId is required");
        }
        String license = normalizeLicense(licenseClass);
        String requestedBank = validateBankVersion(bankVersion);

        SimulationCatalogResponse catalog = resolveCatalog(license, requestedBank, authorization);
        String resolvedBank = requestedBank != null ? requestedBank : catalog.bankVersion();
        Instant now = Instant.now();

        Map<Integer, ChapterAggregate> byChapter = new HashMap<>();
        jdbcTemplate.query("""
                SELECT chapter_id,
                       COUNT(*) FILTER (WHERE completed_attempt_count > 0 AND best_score IS NOT NULL)::integer AS practiced,
                       COUNT(*) FILTER (WHERE completed_attempt_count > 0 AND best_score = 5)::integer AS perfect,
                       COUNT(*) FILTER (WHERE completed_attempt_count > 0 AND best_score IS NOT NULL AND best_score < 5)::integer AS need_review,
                       COUNT(*) FILTER (WHERE is_bookmarked)::integer AS bookmarked,
                       MAX(last_studied_at) FILTER (WHERE completed_attempt_count > 0) AS last_studied_at
                FROM user_simulation_progress
                WHERE user_id = ?
                  AND bank_version = ?
                GROUP BY chapter_id
                """,
                rs -> {
                    Timestamp ts = rs.getTimestamp("last_studied_at");
                    byChapter.put(
                            rs.getInt("chapter_id"),
                            new ChapterAggregate(
                                    rs.getInt("practiced"),
                                    rs.getInt("perfect"),
                                    rs.getInt("need_review"),
                                    rs.getInt("bookmarked"),
                                    ts != null ? ts.toInstant() : null
                            )
                    );
                },
                userId, resolvedBank);

        List<SimulationCatalogResponse.Chapter> sortedChapters = catalog.chapters().stream()
                .sorted(Comparator.comparingInt(SimulationCatalogResponse.Chapter::chapterId))
                .toList();

        List<Map<String, Object>> chapterRows = new ArrayList<>();
        int totalAll = 0;
        int practicedAll = 0;
        int perfectAll = 0;
        int needReviewAll = 0;
        int bookmarkAll = 0;

        for (SimulationCatalogResponse.Chapter chapter : sortedChapters) {
            int total = Math.max(0, chapter.totalScenarios());
            ChapterAggregate agg = byChapter.getOrDefault(chapter.chapterId(), ChapterAggregate.ZERO);

            int perfect = Math.min(Math.max(0, agg.perfect()), total);
            int needReview = Math.min(Math.max(0, agg.needReview()), Math.max(0, total - perfect));
            int practiced = perfect + needReview;
            int bookmarks = Math.max(0, agg.bookmarked());

            totalAll += total;
            practicedAll += practiced;
            perfectAll += perfect;
            needReviewAll += needReview;
            bookmarkAll += bookmarks;

            var row = new LinkedHashMap<String, Object>();
            row.put("chapterId", chapter.chapterId());
            row.put("chapterName", resolveChapterName(chapter));
            row.put("totalScenarios", total);
            row.put("practicedScenarios", practiced);
            row.put("completionPercent", percent(practiced, total));
            row.put("needReviewCount", needReview);
            row.put("perfectScenarios", perfect);
            row.put("bookmarkedScenarios", bookmarks);
            row.put("bookmarkCount", bookmarks);
            row.put("lastStudiedAt", agg.lastStudiedAt());
            row.put("status", status(practiced, total));
            row.put("navigation", Map.of(
                    "targetKind", "SIMULATION_CHAPTER",
                    "chapterId", chapter.chapterId(),
                    "bankVersion", resolvedBank,
                    "path", "/practice/simulations/chapters/" + chapter.chapterId()
            ));
            chapterRows.add(row);
        }

        var sync = new LinkedHashMap<String, Object>();
        sync.put("sequence", 1L);
        sync.put("asOf", now);
        sync.put("receivedAt", now);
        sync.put("complete", true);
        sync.put("bankReady", true);
        sync.put("bankVersion", resolvedBank);
        sync.put("status", "READY");
        sync.put("contiguousSequence", 1L);
        sync.put("pendingThrough", 1L);

        var out = new LinkedHashMap<String, Object>();
        out.put("performanceMode", "COMBINED");
        out.put("licenseClass", license);
        out.put("bankVersion", resolvedBank);
        out.put("module", "SIMULATION");
        out.put("progressScope", "USER_BANK_VERSION_SHARED_LICENSES");
        out.put("achievementScope", "DTS_SIMULATION_120_V1");
        out.put("asOf", now);
        out.put("dataStatus", "READY");
        out.put("simulationReady", true);
        out.put("sourceWatermark", 1L);
        out.put("syncStatus", sync);
        out.put("totalScenarios", totalAll);
        out.put("practicedScenarios", practicedAll);
        out.put("completionPercent", percent(practicedAll, totalAll));
        out.put("perfectScenarios", perfectAll);
        out.put("needReviewCount", needReviewAll);
        out.put("bookmarkedScenarios", bookmarkAll);
        out.put("bookmarkCount", bookmarkAll);
        out.put("status", status(practicedAll, totalAll));
        out.put("chapters", chapterRows);
        return out;
    }

    private SimulationCatalogResponse resolveCatalog(String license, String requestedBank, String authorization) {
        String cacheKey = license + "|" + (requestedBank == null ? "CURRENT" : requestedBank);
        CachedCatalog cached = catalogCache.get(cacheKey);
        if (cached != null && !cached.isExpired()) {
            return cached.catalog();
        }
        if (catalogClient != null && authorization != null && authorization.startsWith("Bearer ")) {
            try {
                SimulationCatalogResponse fetched = catalogClient.get(license, requestedBank, authorization);
                if (fetched == null || fetched.bankVersion() == null || fetched.bankVersion().isBlank()
                        || (requestedBank != null && !requestedBank.equals(fetched.bankVersion()))) {
                    throw new IllegalStateException("Unavailable or mismatched simulation bank");
                }
                catalogCache.put(cacheKey, new CachedCatalog(fetched, Instant.now().plus(CATALOG_CACHE_TTL)));
                return fetched;
            } catch (Exception ex) {
                log.warn("Simulation catalog fallback for license={}, bank={}: {}", license, requestedBank, ex.getMessage());
            }
        }
        if (cached != null && (requestedBank != null || DEFAULT_BANK_VERSION.equals(cached.catalog().bankVersion()))) {
            return cached.catalog();
        }
        return new SimulationCatalogResponse(
                license,
                requestedBank != null ? requestedBank : DEFAULT_BANK_VERSION,
                null,
                null,
                true,
                120,
                DEFAULT_CHAPTERS
        );
    }

    private static String normalizeLicense(String licenseClass) {
        if (licenseClass == null || licenseClass.isBlank()) {
            throw BusinessException.badRequest("licenseClass is required");
        }
        String normalized = licenseClass.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z0-9]{1,10}") || !SIMULATION_LICENSES.contains(normalized)) {
            throw BusinessException.badRequest("Invalid licenseClass for simulation: " + licenseClass);
        }
        return normalized;
    }

    private static String validateBankVersion(String bankVersion) {
        if (bankVersion == null || bankVersion.isBlank()) {
            return null;
        }
        String trimmed = bankVersion.trim();
        if (!trimmed.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")) {
            throw BusinessException.badRequest("Invalid bankVersion");
        }
        return trimmed;
    }

    private static String resolveChapterName(SimulationCatalogResponse.Chapter chapter) {
        if (chapter.chapterName() != null && !chapter.chapterName().isBlank()) {
            return chapter.chapterName().trim();
        }
        return DEFAULT_CHAPTERS.stream()
                .filter(c -> c.chapterId() == chapter.chapterId())
                .map(SimulationCatalogResponse.Chapter::chapterName)
                .findFirst()
                .orElse("Chương " + chapter.chapterId());
    }

    private static int percent(int count, int total) {
        return total <= 0 ? 0 : Math.round(count * 100f / total);
    }

    private static String status(int practiced, int total) {
        if (practiced <= 0) return "NOT_STARTED";
        return (total > 0 && practiced >= total) ? "COMPLETED" : "IN_PROGRESS";
    }

    private record ChapterAggregate(int practiced, int perfect, int needReview, int bookmarked, Instant lastStudiedAt) {
        static final ChapterAggregate ZERO = new ChapterAggregate(0, 0, 0, 0, null);
    }

    private record CachedCatalog(SimulationCatalogResponse catalog, Instant expiresAt) {
        boolean isExpired() {
            return Instant.now().isAfter(expiresAt);
        }
    }
}
