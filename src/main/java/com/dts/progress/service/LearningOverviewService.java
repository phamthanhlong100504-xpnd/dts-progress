package com.dts.progress.service;

import com.dts.progress.dto.response.LearningBankCatalogResponse;
import com.dts.progress.dto.response.LearningOverviewResponse;
import com.dts.progress.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class LearningOverviewService {

    private static final String DEFAULT_BANK = "dts-2026-600-v1";
    private static final Duration CATALOG_CACHE_TTL = Duration.ofMinutes(5);
    private static final List<LearningBankCatalogResponse.Chapter> DEFAULT_CHAPTERS = List.of(
            new LearningBankCatalogResponse.Chapter(1, "Quy định chung và quy tắc giao thông đường bộ", 166, 20),
            new LearningBankCatalogResponse.Chapter(2, "Văn hóa giao thông, đạo đức người lái xe, kỹ năng PCCC và cứu hộ, cứu nạn", 26, 4),
            new LearningBankCatalogResponse.Chapter(3, "Kỹ thuật lái xe", 74, 12),
            new LearningBankCatalogResponse.Chapter(4, "Cấu tạo và sửa chữa", 35, 0),
            new LearningBankCatalogResponse.Chapter(5, "Báo hiệu đường bộ", 115, 0),
            new LearningBankCatalogResponse.Chapter(6, "Giải thế sa hình và kỹ năng xử lý tình huống giao thông", 184, 24)
    );

    private final JdbcTemplate jdbcTemplate;
    private final PracticeLearningBankClient catalogClient;
    private final Map<String, CachedCatalog> catalogCache = new ConcurrentHashMap<>();

    @Transactional(readOnly = true)
    public LearningOverviewResponse get(
            UUID userId,
            String licenseClass,
            String authorization
    ) {
        if (userId == null || licenseClass == null || licenseClass.isBlank()) {
            throw BusinessException.badRequest("License class is required");
        }

        String license = licenseClass.trim().toUpperCase(Locale.ROOT);
        LearningBankCatalogResponse catalog = resolveCatalog(license, authorization);

        Map<Integer, Stats> stats = new HashMap<>();

        jdbcTemplate.query("""
                SELECT chapter_id,
                       COUNT(*) FILTER (
                           WHERE selected_answer IS NOT NULL
                              OR chapter_learned
                              OR critical_learned
                       )::integer AS learned,
                       COUNT(*) FILTER (
                           WHERE needs_review
                       )::integer AS review,
                       COUNT(*) FILTER (
                           WHERE is_critical
                             AND (selected_answer IS NOT NULL OR chapter_learned OR critical_learned)
                       )::integer AS critical,
                       MAX(last_studied_at) AS last_studied_at
                FROM user_question_progress
                WHERE user_id = ?
                  AND license_class = ?
                  AND bank_version = ?
                GROUP BY chapter_id
                """,
                rs -> {
                    Timestamp last = rs.getTimestamp("last_studied_at");

                    stats.put(
                            rs.getInt("chapter_id"),
                            new Stats(
                                    rs.getInt("learned"),
                                    rs.getInt("review"),
                                    rs.getInt("critical"),
                                    last == null ? null : last.toInstant()
                            )
                    );
                },
                userId,
                license,
                catalog.bankVersion()
        );

        List<LearningOverviewResponse.Chapter> chapters =
                catalog.chapters()
                        .stream()
                        .filter(chapter -> chapter.totalQuestions() > 0)
                        .map(chapter -> {
                            String chapterName = (chapter.chapterName() == null || chapter.chapterName().isBlank())
                                    ? "Chương " + chapter.chapterId()
                                    : chapter.chapterName();

                            Stats value = stats.getOrDefault(
                                    chapter.chapterId(),
                                    Stats.ZERO
                            );

                            // Clamp counts to canonical bank bounds so deactivated/reclassified
                            // questions in Practice never break overview rendering with 409.
                            int learnedCount = Math.min(Math.max(0, value.learned()), chapter.totalQuestions());
                            int reviewCount = Math.min(Math.max(0, value.review()), chapter.totalQuestions());
                            int criticalCount = Math.min(Math.max(0, value.critical()), Math.max(0, chapter.criticalQuestions()));

                            return new LearningOverviewResponse.Chapter(
                                    chapter.chapterId(),
                                    chapterName,
                                    chapter.totalQuestions(),
                                    learnedCount,
                                    percent(
                                            learnedCount,
                                            chapter.totalQuestions()
                                    ),
                                    status(
                                            learnedCount,
                                            chapter.totalQuestions()
                                    ),
                                    reviewCount,
                                    criticalCount,
                                    value.lastStudiedAt()
                            );
                        })
                        .toList();

        int learned = chapters.stream()
                .mapToInt(LearningOverviewResponse.Chapter::learnedQuestions)
                .sum();

        int review = chapters.stream()
                .mapToInt(LearningOverviewResponse.Chapter::needReviewCount)
                .sum();

        int critical = Math.min(
                chapters.stream()
                        .mapToInt(LearningOverviewResponse.Chapter::criticalStudiedQuestions)
                        .sum(),
                Math.max(0, catalog.criticalQuestions())
        );

        return new LearningOverviewResponse(
                license,
                catalog.bankVersion(),
                new LearningOverviewResponse.Overall(
                        catalog.totalQuestions(),
                        learned,
                        percent(learned, catalog.totalQuestions()),
                        status(learned, catalog.totalQuestions())
                ),
                new LearningOverviewResponse.Review(review),
                new LearningOverviewResponse.Critical(
                        catalog.criticalQuestions(),
                        critical,
                        percent(critical, catalog.criticalQuestions()),
                        status(critical, catalog.criticalQuestions())
                ),
                chapters
        );
    }

    private LearningBankCatalogResponse resolveCatalog(String license, String authorization) {
        Instant now = Instant.now();
        CachedCatalog cached = catalogCache.get(license);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return cached.catalog();
        }
        try {
            LearningBankCatalogResponse response = catalogClient.get(license, authorization);
            if (response != null && response.chapters() != null && !response.chapters().isEmpty()) {
                catalogCache.put(license, new CachedCatalog(response, now.plus(CATALOG_CACHE_TTL)));
                return response;
            }
        } catch (BusinessException ex) {
            if (ex.getStatus() == HttpStatus.BAD_REQUEST
                    || ex.getStatus() == HttpStatus.UNAUTHORIZED
                    || ex.getStatus() == HttpStatus.FORBIDDEN) {
                throw ex;
            }
            log.warn("Practice catalog unavailable for learning-overview {}, using cached/default fallback: {}",
                    license, ex.getMessage());
        } catch (RuntimeException ex) {
            log.warn("Failed to resolve Practice catalog for learning-overview {}, using fallback: {}",
                    license, ex.getMessage());
        }
        if (cached != null) {
            return cached.catalog();
        }
        return new LearningBankCatalogResponse(license, DEFAULT_BANK, 600, 60, DEFAULT_CHAPTERS);
    }

    private record CachedCatalog(LearningBankCatalogResponse catalog, Instant expiresAt) {}

    private static int percent(int count, int total) {
        return total == 0 ? 0 : Math.round(100f * count / total);
    }

    private static String status(int learned, int total) {
        if (learned == 0 || total == 0) {
            return "NOT_STARTED";
        }
        return learned == total ? "COMPLETED" : "IN_PROGRESS";
    }

    private record Stats(
            int learned,
            int review,
            int critical,
            Instant lastStudiedAt
    ) {
        private static final Stats ZERO = new Stats(0, 0, 0, null);
    }
}