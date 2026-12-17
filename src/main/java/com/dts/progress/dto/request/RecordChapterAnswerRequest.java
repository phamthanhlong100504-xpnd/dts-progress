package com.dts.progress.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

// Existing web/mobile clients may still send these fields. Only Practice grades the answer.
@JsonIgnoreProperties({"isCorrect", "correctAnswer", "explanation", "isCritical"})
public record RecordChapterAnswerRequest(
        @NotBlank @Size(max = 10) String licenseClass,
        @NotNull @Min(1) Integer questionId,
        @NotBlank @Size(max = 10) String selectedAnswer
) {}
