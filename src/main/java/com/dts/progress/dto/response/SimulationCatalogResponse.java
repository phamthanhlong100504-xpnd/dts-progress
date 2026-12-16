package com.dts.progress.dto.response;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SimulationCatalogResponse(
        String licenseClass,
        String bankVersion,
        String scoringVersion,
        String manifestSha256,
        boolean bankReady,
        int totalScenarios,
        List<Chapter> chapters
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Chapter(
            int chapterId,
            @JsonAlias("name") String chapterName,
            int totalScenarios
    ) {}
}
