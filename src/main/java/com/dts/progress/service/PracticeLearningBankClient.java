package com.dts.progress.service;

import com.dts.progress.dto.response.LearningBankCatalogResponse;
import com.dts.progress.exception.BusinessException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Slf4j
@Component
public class PracticeLearningBankClient {

    private final RestClient client;
    private final String practiceUrl;

    public PracticeLearningBankClient(
            RestClient.Builder builder,
            @Value("${practice.service-url:http://localhost:8087}") String practiceUrl
    ) {
        this.practiceUrl = practiceUrl;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(5000);
        this.client = builder.baseUrl(practiceUrl)
                .requestFactory(factory).build();
    }

    public LearningBankCatalogResponse get(String licenseClass, String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw BusinessException.forbidden("Missing bearer token");
        }
        try {
            Envelope response = client.get()
                    .uri(uri -> uri.path("/api/v1/questions/learning-catalog")
                            .queryParam("licenseClass", licenseClass).build())
                    .header("Authorization", authorization)
                    .retrieve()
                    .body(Envelope.class);

            if (response == null || !response.success() || response.data() == null
                    || !licenseClass.equals(response.data().licenseClass())
                    || response.data().bankVersion() == null
                    || response.data().bankVersion().isBlank()
                    || response.data().totalQuestions() <= 0
                    || response.data().chapters() == null) {
                throw BusinessException.of("PRACTICE_RESPONSE",
                        "Invalid Practice learning catalog", HttpStatus.BAD_GATEWAY);
            }
            return response.data();
        } catch (RestClientResponseException error) {
            log.error("Practice catalog call failed with status {} from {}: {}",
                    error.getStatusCode(), practiceUrl, error.getResponseBodyAsString());
            if (error.getStatusCode().value() == 400) {
                throw BusinessException.badRequest("Invalid license class");
            }
            if (error.getStatusCode().value() == 401
                    || error.getStatusCode().value() == 403) {
                throw BusinessException.forbidden("Cannot access Practice catalog");
            }
            throw BusinessException.of("PRACTICE_UNAVAILABLE",
                    "Practice question bank is unavailable", HttpStatus.BAD_GATEWAY);
        } catch (RestClientException error) {
            log.error("Failed to connect to Practice catalog at {}: {}", practiceUrl, error.getMessage());
            throw BusinessException.of("PRACTICE_UNAVAILABLE",
                    "Practice question bank is unavailable", HttpStatus.BAD_GATEWAY);
        }
    }

    public AnswerCheck checkAnswer(String license, String bank, int chapterId, int questionId,
                                   String selected, String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.substring(7).isBlank()) {
            throw BusinessException.forbidden("Missing bearer token");
        }
        AnswerEnvelope envelope;
        try {
            envelope = client.post()
                    .uri(uri -> uri.path("/api/v1/questions/chapter/{chapter}/check-answer")
                            .queryParam("bankVersion", bank).build(chapterId))
                    .header("Authorization", authorization)
                    .body(new AnswerRequest(license, questionId, selected))
                    .retrieve().body(AnswerEnvelope.class);
        } catch (RestClientResponseException ex) {
            switch (ex.getStatusCode().value()) {
                case 400 -> throw BusinessException.badRequest("Invalid question or answer for this chapter");
                case 401, 403 -> throw BusinessException.forbidden("Cannot check chapter answer");
                case 409 -> throw BusinessException.conflict("Question bank changed or invalid. Reload the chapter.");
                default -> throw unavailable();
            }
        } catch (RestClientException ex) {
            throw unavailable();
        }
        AnswerCheck result = envelope != null && envelope.success() ? envelope.data() : null;
        if (result == null || !license.equals(result.licenseClass()) || !bank.equals(result.bankVersion())
                || chapterId != result.chapterId() || questionId != result.questionId()
                || !selected.equals(result.selectedAnswer()) || result.correct() == null || result.critical() == null
                || result.correctAnswer() == null || result.correctAnswer().isBlank()
                || result.correct() != selected.equals(result.correctAnswer())) {
            throw unavailable();
        }
        return result;
    }

    private static BusinessException unavailable() {
        return BusinessException.of("ANSWER_CHECK_UNAVAILABLE",
                "Cannot verify chapter answer. Please retry.", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private record AnswerRequest(String licenseClass, int questionId, String selectedAnswer) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AnswerCheck(String licenseClass, String bankVersion, int chapterId, int questionId,
                              String selectedAnswer, String correctAnswer, Boolean correct,
                              Boolean critical, String explanation) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AnswerEnvelope(boolean success, AnswerCheck data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Envelope(boolean success, LearningBankCatalogResponse data) {}
}
