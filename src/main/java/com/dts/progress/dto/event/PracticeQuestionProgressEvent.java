package com.dts.progress.dto.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record PracticeQuestionProgressEvent(
        UUID eventId,
        String eventType,
        Integer schemaVersion,
        String source,
        Long eventSequence,
        UUID userId,
        String licenseClass,
        String bankVersion,
        Integer questionId,
        Integer chapterId,
        Boolean critical,
        String dimension,
        Boolean learned,
        Boolean needsReview,
        Instant studiedAt,
        String selectedAnswer,
        Boolean isCorrect,
        String examWrongAnswer
) {
    // Existing chapter, critical and interactive review events keep their original contract.
    public PracticeQuestionProgressEvent(
            UUID eventId, String eventType, Integer schemaVersion, String source,
            Long eventSequence, UUID userId, String licenseClass, String bankVersion,
            Integer questionId, Integer chapterId, Boolean critical, String dimension,
            Boolean learned, Boolean needsReview, Instant studiedAt, String selectedAnswer, Boolean isCorrect
    ) {
        this(eventId, eventType, schemaVersion, source, eventSequence, userId, licenseClass,
                bankVersion, questionId, chapterId, critical, dimension, learned, needsReview,
                studiedAt, selectedAnswer, isCorrect, null);
    }

    public PracticeQuestionProgressEvent(
            UUID eventId,
            String eventType,
            Integer schemaVersion,
            String source,
            Long eventSequence,
            UUID userId,
            String licenseClass,
            String bankVersion,
            Integer questionId,
            Integer chapterId,
            Boolean critical,
            String dimension,
            Boolean learned,
            Boolean needsReview,
            Instant studiedAt
    ) {
        this(
                eventId, eventType, schemaVersion, source, eventSequence,
                userId, licenseClass, bankVersion, questionId, chapterId,
                critical, dimension, learned, needsReview, studiedAt,
                null, null
        );
    }
}
