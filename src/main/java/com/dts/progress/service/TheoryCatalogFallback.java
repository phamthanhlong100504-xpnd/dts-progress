package com.dts.progress.service;

import com.dts.progress.dto.response.LearningBankCatalogResponse;
import com.dts.progress.dto.response.LearningBankCatalogResponse.Chapter;
import com.dts.progress.exception.BusinessException;
import org.springframework.http.HttpStatus;

import java.util.List;

/** Read-only snapshot from Content Builder's 2026/600 questions and critical-by-license. */
final class TheoryCatalogFallback {
    private static final String BANK = "dts-2026-600-v1";
    private static final List<String> TITLES = List.of(
            "Quy định chung và quy tắc giao thông đường bộ",
            "Văn hóa giao thông, đạo đức người lái xe, kỹ năng PCCC và cứu hộ, cứu nạn",
            "Kỹ thuật lái xe",
            "Cấu tạo và sửa chữa",
            "Báo hiệu đường bộ",
            "Giải thế sa hình và kỹ năng xử lý tình huống giao thông"
    );

    // Practice returns only chapters containing applicable questions. A1 and A skip IV.
    private static final List<Chapter> MOTORCYCLE = List.of(
            chapter(1, 100, 20), chapter(2, 10, 0), chapter(3, 15, 0),
            chapter(5, 90, 0), chapter(6, 35, 0));
    private static final List<Chapter> B1 = List.of(
            chapter(1, 110, 27), chapter(2, 10, 0), chapter(3, 15, 3),
            chapter(4, 2, 0), chapter(5, 128, 0), chapter(6, 35, 0));
    private static final List<Chapter> FULL = List.of(
            chapter(1, 180, 47), chapter(2, 25, 2), chapter(3, 58, 11),
            chapter(4, 37, 0), chapter(5, 185, 0), chapter(6, 115, 0));

    private TheoryCatalogFallback() {}

    private static Chapter chapter(int id, int total, int critical) {
        return new Chapter(id, TITLES.get(id - 1), total, critical);
    }

    static LearningBankCatalogResponse forLicense(String license) {
        List<Chapter> chapters = switch (license) {
            case "A1", "A" -> MOTORCYCLE;
            case "B1" -> B1;
            case "B", "C1", "C", "D1", "D2", "D", "BE", "C1E", "CE", "D1E", "D2E", "DE" -> FULL;
            case "B2" -> FULL; // Legacy default for older Progress callers only.
            default -> throw BusinessException.of("CATALOG_UNAVAILABLE",
                    "No verified question catalog for this license", HttpStatus.SERVICE_UNAVAILABLE);
        };
        return new LearningBankCatalogResponse(license, BANK,
                chapters.stream().mapToInt(Chapter::totalQuestions).sum(),
                chapters.stream().mapToInt(Chapter::criticalQuestions).sum(), chapters);
    }
}
