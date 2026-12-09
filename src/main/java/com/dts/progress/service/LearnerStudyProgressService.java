package com.dts.progress.service;

import com.dts.progress.dto.response.LearnerProgressModels.*;
import com.dts.progress.dto.response.LearningBankCatalogResponse;
import com.dts.progress.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class LearnerStudyProgressService {

    private static final String DEFAULT_BANK = "dts-2026-600-v1";
    private static final int DEFAULT_CRITICAL_COUNT = 60;
    private static final Duration CATALOG_CACHE_TTL = Duration.ofMinutes(5);

    // Fallback theory chapter question counts when Practice catalog is unavailable
    private static final Map<Integer, Integer> DEFAULT_CHAPTER_COUNTS = Map.of(
            1, 166,
            2, 26,
            3, 74,
            4, 35,
            5, 115,
            6, 184
    );

    private final JdbcTemplate jdbc;
    private final PracticeLearningBankClient catalogClient;
    private final Map<String, CachedCatalog> catalogCache = new ConcurrentHashMap<>();

    @Autowired
    public LearnerStudyProgressService(JdbcTemplate jdbc, PracticeLearningBankClient catalogClient) {
        this.jdbc = jdbc;
        this.catalogClient = catalogClient;
    }

    public LearnerStudyProgressService(JdbcTemplate jdbc) {
        this(jdbc, null);
    }

    @Transactional(readOnly = true)
    public ChapterOverview getChapterOverview(UUID userId, String licenseClass) {
        return getChapterOverview(userId, licenseClass, null);
    }

    @Transactional(readOnly = true)
    public ChapterOverview getChapterOverview(UUID userId, String licenseClass, String authorization) {
        String license = normalize(licenseClass);
        CatalogSnapshot catalog = resolveCatalog(license, authorization);
        String bankVersion = catalog.bankVersion();

        Map<Integer, Integer> learnedMap = new HashMap<>();
        jdbc.query("""
            SELECT chapter_id, COUNT(*)
            FROM user_question_progress
            WHERE user_id = ? AND license_class = ? AND bank_version = ? AND selected_answer IS NOT NULL
            GROUP BY chapter_id
        """, rs -> {
            learnedMap.put(rs.getInt(1), rs.getInt(2));
        }, userId, license, bankVersion);

        Map<Integer, LearningCursor> cursorMap = new HashMap<>();
        jdbc.query("""
            SELECT chapter_id, last_question_id, last_studied_at
            FROM learning_cursors
            WHERE user_id = ? AND license_class = ? AND bank_version = ?
        """, rs -> {
            int ch = rs.getInt(1);
            int qId = rs.getInt(2);
            cursorMap.put(ch, new LearningCursor(
                    ch,
                    qId > 0 ? qId : null,
                    qId > 0 ? qId : null,
                    formatTs(rs.getObject(3, OffsetDateTime.class))
            ));
        }, userId, license, bankVersion);

        List<ChapterOverviewItem> chapters = new ArrayList<>();
        int totalAll = 0;
        int learnedAll = 0;

        for (Map.Entry<Integer, Integer> entry : catalog.chapterCounts().entrySet()) {
            int ch = entry.getKey();
            int total = entry.getValue();
            int learned = Math.min(learnedMap.getOrDefault(ch, 0), total);
            totalAll += total;
            learnedAll += learned;

            double pct = total > 0 ? Math.round(((double) learned / total) * 1000.0) / 10.0 : 0.0;
            String status = learned == 0 ? "NOT_STARTED" : (learned >= total ? "COMPLETED" : "IN_PROGRESS");
            LearningCursor cur = cursorMap.get(ch);

            chapters.add(new ChapterOverviewItem(
                    ch,
                    total,
                    learned,
                    pct,
                    status,
                    cur != null ? cur.lastQuestionId() : null,
                    cur != null ? cur.resumeQuestionId() : null,
                    cur != null ? cur.lastStudiedAt() : null
            ));
        }

        double totalPct = totalAll > 0 ? Math.round(((double) learnedAll / totalAll) * 1000.0) / 10.0 : 0.0;
        return new ChapterOverview(license, bankVersion, totalAll, learnedAll, totalPct, chapters);
    }

    @Transactional(readOnly = true)
    public List<LearnedAnswer> getChapterAnswers(UUID userId, String licenseClass, int chapterId) {
        return getChapterAnswers(userId, licenseClass, chapterId, null);
    }

    @Transactional(readOnly = true)
    public List<LearnedAnswer> getChapterAnswers(UUID userId, String licenseClass, int chapterId, String authorization) {
        requirePositive(chapterId, "chapterId");
        String license = normalize(licenseClass);
        String bankVersion = resolveCatalog(license, authorization).bankVersion();
        return jdbc.query("""
            SELECT question_id, COALESCE(selected_answer, ''), COALESCE(is_correct, false),
                   last_studied_at, last_answered_at
            FROM user_question_progress
            WHERE user_id = ? AND license_class = ? AND bank_version = ? AND chapter_id = ? AND selected_answer IS NOT NULL
            ORDER BY question_id ASC
        """, (rs, rowNum) -> new LearnedAnswer(
            rs.getInt(1),
            rs.getString(2),
            rs.getBoolean(3),
            formatTs(rs.getObject(4, OffsetDateTime.class)),
            formatTs(rs.getObject(5, OffsetDateTime.class))
        ), userId, license, bankVersion, chapterId);
    }

    @Transactional(readOnly = true)
    public LearningCursor getChapterCursor(UUID userId, String licenseClass, int chapterId) {
        return getChapterCursor(userId, licenseClass, chapterId, null);
    }

    @Transactional(readOnly = true)
    public LearningCursor getChapterCursor(UUID userId, String licenseClass, int chapterId, String authorization) {
        requirePositive(chapterId, "chapterId");
        String license = normalize(licenseClass);
        String bankVersion = resolveCatalog(license, authorization).bankVersion();
        List<LearningCursor> list = jdbc.query("""
            SELECT chapter_id, last_question_id, last_studied_at
            FROM learning_cursors
            WHERE user_id = ? AND license_class = ? AND bank_version = ? AND chapter_id = ?
        """, (rs, rowNum) -> {
            int qId = rs.getInt(2);
            return new LearningCursor(
                rs.getInt(1),
                qId > 0 ? qId : null,
                qId > 0 ? qId : null,
                formatTs(rs.getObject(3, OffsetDateTime.class))
            );
        }, userId, license, bankVersion, chapterId);

        return list.isEmpty() ? new LearningCursor(chapterId, null, null, null) : list.get(0);
    }

    @Transactional
    public LearningCursor saveChapterCursor(UUID userId, String licenseClass, int chapterId, int questionId) {
        return saveChapterCursor(userId, licenseClass, chapterId, questionId, null);
    }

    @Transactional
    public LearningCursor saveChapterCursor(UUID userId, String licenseClass, int chapterId, int questionId, String authorization) {
        requirePositive(chapterId, "chapterId");
        requirePositive(questionId, "questionId");
        String license = normalize(licenseClass);
        String bankVersion = resolveCatalog(license, authorization).bankVersion();
        OffsetDateTime now = OffsetDateTime.now();

        jdbc.update("""
            INSERT INTO learning_cursors (user_id, license_class, bank_version, chapter_id, last_question_id, last_studied_at)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (user_id, license_class, bank_version, chapter_id) DO UPDATE SET
                last_question_id = EXCLUDED.last_question_id,
                last_studied_at = EXCLUDED.last_studied_at
        """, userId, license, bankVersion, chapterId, questionId, now);

        return new LearningCursor(chapterId, questionId, questionId, formatTs(now));
    }

    @Transactional(readOnly = true)
    public Bookmarks getChapterBookmarks(UUID userId, String licenseClass, int chapterId) {
        return getChapterBookmarks(userId, licenseClass, chapterId, null);
    }

    @Transactional(readOnly = true)
    public Bookmarks getChapterBookmarks(UUID userId, String licenseClass, int chapterId, String authorization) {
        requirePositive(chapterId, "chapterId");
        String license = normalize(licenseClass);
        String bankVersion = resolveCatalog(license, authorization).bankVersion();
        List<Integer> ids = jdbc.queryForList("""
            SELECT question_id
            FROM user_question_progress
            WHERE user_id = ? AND license_class = ? AND bank_version = ? AND chapter_id = ? AND is_bookmarked IS TRUE
            ORDER BY question_id ASC
        """, Integer.class, userId, license, bankVersion, chapterId);

        return new Bookmarks(chapterId, license, ids);
    }

    @Transactional(readOnly = true)
    public List<Integer> getAllBookmarks(UUID userId, String licenseClass) {
        String license = normalize(licenseClass);
        String bankVersion = resolveCatalog(license, null).bankVersion();
        return jdbc.queryForList("""
            SELECT question_id
            FROM user_question_progress
            WHERE user_id = ? AND license_class = ? AND bank_version = ? AND is_bookmarked IS TRUE
            ORDER BY question_id ASC
        """, Integer.class, userId, license, bankVersion);
    }

    @Transactional(readOnly = true)
    public BookmarksOverview getBookmarksOverview(UUID userId, String licenseClass, String authorization) {
        String license = normalize(licenseClass);
        String bankVersion = resolveCatalog(license, authorization).bankVersion();
        List<BookmarkedQuestionItem> questions = jdbc.query("""
            SELECT question_id, chapter_id, COALESCE(is_critical, false),
                   selected_answer, is_correct, bookmarked_at, last_answered_at
            FROM user_question_progress
            WHERE user_id = ? AND license_class = ? AND bank_version = ? AND is_bookmarked IS TRUE
            ORDER BY bookmarked_at DESC NULLS LAST, question_id ASC
        """, (rs, rowNum) -> new BookmarkedQuestionItem(
            rs.getInt(1),
            rs.getInt(2),
            rs.getBoolean(3),
            rs.getString(4),
            rs.getObject(5) != null ? rs.getBoolean(5) : null,
            formatTs(rs.getObject(6, OffsetDateTime.class)),
            formatTs(rs.getObject(7, OffsetDateTime.class))
        ), userId, license, bankVersion);

        Map<Integer, Integer> countsByChapter = new TreeMap<>();
        for (BookmarkedQuestionItem item : questions) {
            countsByChapter.merge(item.chapterId(), 1, Integer::sum);
        }
        List<BookmarkChapterCount> byChapter = countsByChapter.entrySet().stream()
                .map(entry -> new BookmarkChapterCount(entry.getKey(), entry.getValue()))
                .toList();

        int total = questions.size();
        return new BookmarksOverview(license, total, total > 0, byChapter, questions);
    }

    @Transactional
    public BookmarkResponse setBookmark(UUID userId, String licenseClass, int chapterId, int questionId, boolean bookmarked) {
        return setBookmark(userId, licenseClass, chapterId, questionId, bookmarked, null);
    }

    @Transactional
    public BookmarkResponse setBookmark(UUID userId, String licenseClass, int chapterId, int questionId, boolean bookmarked, String authorization) {
        requirePositive(chapterId, "chapterId");
        requirePositive(questionId, "questionId");
        String license = normalize(licenseClass);
        String bankVersion = resolveCatalog(license, authorization).bankVersion();
        OffsetDateTime now = OffsetDateTime.now();

        jdbc.update("""
            INSERT INTO user_question_progress (
                user_id, license_class, bank_version, question_id, chapter_id, is_critical,
                is_bookmarked, bookmarked_at, last_studied_at
            ) VALUES (?, ?, ?, ?, ?, false, ?, ?, ?)
            ON CONFLICT (user_id, license_class, bank_version, question_id) DO UPDATE SET
                is_bookmarked = EXCLUDED.is_bookmarked,
                bookmarked_at = CASE WHEN EXCLUDED.is_bookmarked THEN EXCLUDED.bookmarked_at ELSE user_question_progress.bookmarked_at END
        """, userId, license, bankVersion, questionId, chapterId, bookmarked, now, now);

        return new BookmarkResponse(chapterId, questionId, license, bookmarked);
    }

    @Transactional
    public AnswerRecordResponse recordChapterAnswer(
            UUID userId, String licenseClass, int chapterId, int questionId,
            String selectedAnswer, boolean isCorrect, String correctAnswer, String explanation
    ) {
        return recordChapterAnswer(userId, licenseClass, chapterId, questionId, selectedAnswer, isCorrect, correctAnswer, explanation, false, null);
    }

    @Transactional
    public AnswerRecordResponse recordChapterAnswer(
            UUID userId, String licenseClass, int chapterId, int questionId,
            String selectedAnswer, boolean isCorrect, String correctAnswer, String explanation,
            boolean isCritical
    ) {
        return recordChapterAnswer(userId, licenseClass, chapterId, questionId, selectedAnswer, isCorrect, correctAnswer, explanation, isCritical, null);
    }

    @Transactional
    public AnswerRecordResponse recordChapterAnswer(
            UUID userId, String licenseClass, int chapterId, int questionId,
            String selectedAnswer, boolean isCorrect, String correctAnswer, String explanation,
            boolean isCritical, String authorization
    ) {
        requirePositive(chapterId, "chapterId");
        requirePositive(questionId, "questionId");
        String license = normalize(licenseClass);
        String sanitizedAnswer = selectedAnswer == null ? "" : selectedAnswer.trim();
        if (sanitizedAnswer.length() > 10) {
            throw BusinessException.badRequest("selectedAnswer must be at most 10 characters");
        }
        String bankVersion = resolveCatalog(license, authorization).bankVersion();
        OffsetDateTime now = OffsetDateTime.now();

        jdbc.update("""
            INSERT INTO user_question_progress (
                user_id, license_class, bank_version, question_id, chapter_id, is_critical,
                selected_answer, is_correct, chapter_learned, critical_learned, last_answered_at, last_studied_at,
                last_wrong_answer, last_wrong_at, needs_review
            ) VALUES (
                ?, ?, ?, ?, ?, ?,
                ?, ?, true, ?, ?, ?,
                CASE WHEN ? THEN NULL ELSE ? END,
                CASE WHEN ? THEN NULL ELSE ? END,
                NOT ?
            )
            ON CONFLICT (user_id, license_class, bank_version, question_id) DO UPDATE SET
                is_critical = CASE WHEN user_question_progress.is_critical IS TRUE THEN TRUE ELSE EXCLUDED.is_critical END,
                critical_learned = CASE WHEN (user_question_progress.is_critical IS TRUE OR EXCLUDED.is_critical IS TRUE)
                                        THEN TRUE
                                        ELSE user_question_progress.critical_learned END,
                selected_answer = EXCLUDED.selected_answer,
                is_correct = EXCLUDED.is_correct,
                chapter_learned = true,
                last_answered_at = EXCLUDED.last_answered_at,
                last_studied_at = EXCLUDED.last_studied_at,
                last_wrong_answer = CASE WHEN EXCLUDED.is_correct THEN user_question_progress.last_wrong_answer ELSE EXCLUDED.selected_answer END,
                last_wrong_at = CASE WHEN EXCLUDED.is_correct THEN user_question_progress.last_wrong_at ELSE EXCLUDED.last_answered_at END,
                needs_review = CASE WHEN NOT EXCLUDED.is_correct THEN TRUE ELSE user_question_progress.needs_review END
        """, userId, license, bankVersion, questionId, chapterId, isCritical,
             sanitizedAnswer, isCorrect, isCritical, now, now,
             isCorrect, sanitizedAnswer,
             isCorrect, now,
             isCorrect);

        return new AnswerRecordResponse(
                questionId, sanitizedAnswer, isCorrect, correctAnswer, explanation, formatTs(now)
        );
    }

    @Transactional(readOnly = true)
    public CriticalOverview getCriticalOverview(UUID userId, String licenseClass) {
        return getCriticalOverview(userId, licenseClass, null);
    }

    @Transactional(readOnly = true)
    public CriticalOverview getCriticalOverview(UUID userId, String licenseClass, String authorization) {
        String license = normalize(licenseClass);
        CatalogSnapshot catalog = resolveCatalog(license, authorization);
        String bankVersion = catalog.bankVersion();

        List<CriticalItem> questions = jdbc.query("""
            SELECT question_id, chapter_id,
                   (COALESCE(critical_learned, false) OR selected_answer IS NOT NULL OR COALESCE(chapter_learned, false)) AS learned,
                   selected_answer, is_correct, last_studied_at
            FROM user_question_progress
            WHERE user_id = ? AND license_class = ? AND bank_version = ? AND is_critical IS TRUE
            ORDER BY question_id ASC
        """, (rs, rowNum) -> new CriticalItem(
            rs.getInt(1),
            rs.getInt(2),
            rs.getBoolean(3),
            rs.getString(4),
            rs.getObject(5) != null ? rs.getBoolean(5) : null,
            formatTs(rs.getObject(6, OffsetDateTime.class))
        ), userId, license, bankVersion);

        int totalQuestions = catalog.criticalQuestions();
        int learnedQuestions = Math.min((int) questions.stream().filter(CriticalItem::learned).count(), totalQuestions);
        double completionPercent = totalQuestions > 0 ? Math.round((double) learnedQuestions / totalQuestions * 100.0) : 0.0;
        int currentPosition = totalQuestions == 0 ? 0 : (questions.isEmpty() ? 1 : Math.min(learnedQuestions + 1, totalQuestions));
        boolean hasProgress = learnedQuestions > 0;
        boolean completed = totalQuestions > 0 && learnedQuestions >= totalQuestions;
        String lastStudiedAt = questions.stream()
                .map(CriticalItem::lastStudiedAt)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(null);

        return new CriticalOverview(
                license,
                totalQuestions,
                learnedQuestions,
                totalQuestions,
                learnedQuestions,
                Math.max(0, totalQuestions - learnedQuestions),
                completionPercent,
                currentPosition,
                hasProgress,
                completed,
                lastStudiedAt,
                questions
        );
    }

    @Transactional(readOnly = true)
    public WrongOverview getWrongOverview(UUID userId, String licenseClass) {
        return getWrongOverview(userId, licenseClass, null);
    }

    @Transactional(readOnly = true)
    public WrongOverview getWrongOverview(UUID userId, String licenseClass, String authorization) {
        String license = normalize(licenseClass);
        String bankVersion = resolveCatalog(license, authorization).bankVersion();
        List<WrongItem> questions = jdbc.query("""
            SELECT question_id, chapter_id, COALESCE(is_critical, false),
                   COALESCE(last_wrong_answer, ''), last_wrong_at, last_answered_at
            FROM user_question_progress
            WHERE user_id = ? AND license_class = ? AND bank_version = ? AND needs_review IS TRUE
            ORDER BY last_wrong_at DESC NULLS LAST
        """, (rs, rowNum) -> new WrongItem(
            rs.getInt(1),
            rs.getInt(2),
            rs.getBoolean(3),
            rs.getString(4),
            formatTs(rs.getObject(5, OffsetDateTime.class)),
            formatTs(rs.getObject(6, OffsetDateTime.class))
        ), userId, license, bankVersion);

        int totalWrong = questions.size();
        boolean hasWrong = totalWrong > 0;
        return new WrongOverview(
                license,
                totalWrong,
                hasWrong,
                totalWrong,
                totalWrong,
                questions
        );
    }

    private CatalogSnapshot resolveCatalog(String license, String authorization) {
        Instant now = Instant.now();
        CachedCatalog cached = catalogCache.get(license);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return cached.snapshot();
        }
        if (catalogClient != null && authorization != null && authorization.startsWith("Bearer ")) {
            try {
                LearningBankCatalogResponse response = catalogClient.get(license, authorization);
                if (response != null && response.chapters() != null && !response.chapters().isEmpty()) {
                    Map<Integer, Integer> counts = new LinkedHashMap<>();
                    for (LearningBankCatalogResponse.Chapter ch : response.chapters()) {
                        counts.put(ch.chapterId(), ch.totalQuestions());
                    }
                    CatalogSnapshot snapshot = new CatalogSnapshot(
                            response.bankVersion(),
                            response.criticalQuestions(),
                            Collections.unmodifiableMap(counts)
                    );
                    catalogCache.put(license, new CachedCatalog(snapshot, now.plus(CATALOG_CACHE_TTL)));
                    return snapshot;
                }
            } catch (BusinessException ex) {
                if (ex.getStatus() == HttpStatus.BAD_REQUEST || ex.getStatus() == HttpStatus.FORBIDDEN) {
                    throw ex;
                }
                log.warn("Practice catalog unavailable for license {}, falling back to cached/default counts: {}",
                        license, ex.getMessage());
            } catch (RuntimeException ex) {
                log.warn("Failed to resolve Practice catalog for license {}, falling back: {}",
                        license, ex.getMessage());
            }
        }
        if (cached != null) {
            return cached.snapshot();
        }
        return new CatalogSnapshot(DEFAULT_BANK, DEFAULT_CRITICAL_COUNT, new TreeMap<>(DEFAULT_CHAPTER_COUNTS));
    }

    private static void requirePositive(int value, String field) {
        if (value < 1) {
            throw BusinessException.badRequest(field + " must be positive");
        }
    }

    private static String normalize(String licenseClass) {
        if (licenseClass == null || licenseClass.isBlank()) {
            return "B2";
        }
        String normalized = licenseClass.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z0-9]{1,10}")) {
            throw BusinessException.badRequest("Invalid licenseClass");
        }
        return normalized;
    }

    private static String formatTs(OffsetDateTime ts) {
        return ts == null ? null : ts.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private record CatalogSnapshot(String bankVersion, int criticalQuestions, Map<Integer, Integer> chapterCounts) {}
    private record CachedCatalog(CatalogSnapshot snapshot, Instant expiresAt) {}
}
