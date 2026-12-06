package com.dts.progress.security;

import com.dts.progress.exception.BusinessException;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Validates the shared internal service key using constant-time comparison.
 */
@Slf4j
@Component
public class InternalKeyValidator {

    private final String internalKey;

    public InternalKeyValidator(@Value("${progress.internal-key:}") String internalKey) {
        this.internalKey = internalKey == null ? "" : internalKey;
    }

    @PostConstruct
    void checkConfigured() {
        if (internalKey.isBlank()) {
            log.warn("progress.internal-key (EXAM_PROGRESS_INTERNAL_KEY) is not configured; all /internal/v1/practice/** requests will be rejected.");
        }
    }

    public void validate(String providedKey) {
        if (internalKey.isBlank()
                || providedKey == null
                || !MessageDigest.isEqual(
                        internalKey.getBytes(StandardCharsets.UTF_8),
                        providedKey.getBytes(StandardCharsets.UTF_8))) {
            throw BusinessException.of(
                    "INTERNAL_AUTH_REQUIRED",
                    "Internal authentication required",
                    HttpStatus.FORBIDDEN
            );
        }
    }
}
