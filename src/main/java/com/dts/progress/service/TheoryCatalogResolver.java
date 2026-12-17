package com.dts.progress.service;

import com.dts.progress.dto.response.LearningBankCatalogResponse;
import com.dts.progress.dto.response.LearningBankCatalogResponse.Chapter;
import com.dts.progress.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** One Practice catalog per license shared by all theory progress views. */
@Component
@Slf4j
public class TheoryCatalogResolver {
    private static final Duration TTL = Duration.ofMinutes(5);
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final PracticeLearningBankClient client;
    private final Clock clock;

    @Autowired
    public TheoryCatalogResolver(PracticeLearningBankClient client) {
        this(client, Clock.systemUTC());
    }

    TheoryCatalogResolver(PracticeLearningBankClient client, Clock clock) {
        this.client = client;
        this.clock = clock;
    }

    LearningBankCatalogResponse read(String license, String authorization) {
        LearningBankCatalogResponse current = current(license, authorization);
        if (current != null) {
            return current;
        }
        Cached previous = cache.get(license);
        return previous != null ? previous.catalog() : TheoryCatalogFallback.forLicense(license);
    }

    String bankForWrite(String license, String authorization) {
        LearningBankCatalogResponse current = current(license, authorization);
        if (current == null) {
            throw BusinessException.of("CATALOG_UNAVAILABLE",
                    "Cannot verify the current question bank. Please retry.", HttpStatus.SERVICE_UNAVAILABLE);
        }
        return current.bankVersion();
    }

    // Only a successful Practice response starts a new TTL. Never cache a fallback.
    private LearningBankCatalogResponse current(String license, String authorization) {
        Instant now = clock.instant();
        Cached cached = cache.get(license);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return cached.catalog();
        }
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return null; // Internal progress reads can arrive without a learner token.
        }
        try {
            LearningBankCatalogResponse response = client.get(license, authorization);
            if (valid(license, response)) {
                cache.put(license, new Cached(response, now.plus(TTL)));
                return response;
            }
            log.warn("Invalid Practice catalog for {}", license);
        } catch (BusinessException ex) {
            if (!ex.getStatus().is5xxServerError()) {
                throw ex;
            }
            log.warn("Practice catalog unavailable for {} ({})", license, ex.getErrorCode());
        }
        return null;
    }

    private static boolean valid(String license, LearningBankCatalogResponse catalog) {
        if (catalog == null || !license.equals(catalog.licenseClass())
                || catalog.bankVersion() == null || catalog.bankVersion().isBlank()
                || catalog.chapters() == null || catalog.chapters().isEmpty()) {
            return false;
        }
        Set<Integer> seen = new HashSet<>();
        long total = 0;
        long critical = 0;
        for (Chapter chapter : catalog.chapters()) {
            if (chapter == null || chapter.chapterId() <= 0 || !seen.add(chapter.chapterId())
                    || chapter.totalQuestions() <= 0 || chapter.criticalQuestions() < 0
                    || chapter.criticalQuestions() > chapter.totalQuestions()) {
                return false;
            }
            total += chapter.totalQuestions();
            critical += chapter.criticalQuestions();
        }
        return total == catalog.totalQuestions() && critical == catalog.criticalQuestions();
    }

    private record Cached(LearningBankCatalogResponse catalog, Instant expiresAt) {}
}
