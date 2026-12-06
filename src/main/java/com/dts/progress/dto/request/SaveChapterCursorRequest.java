package com.dts.progress.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SaveChapterCursorRequest(
        @Size(max = 10, message = "licenseClass must be at most 10 characters")
        String licenseClass,

        @NotNull(message = "questionId is required")
        @Min(value = 1, message = "questionId must be positive")
        Integer questionId
) {}
