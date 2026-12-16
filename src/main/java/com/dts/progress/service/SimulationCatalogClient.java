package com.dts.progress.service;

import com.dts.progress.dto.response.SimulationCatalogResponse;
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
public class SimulationCatalogClient {

    private final RestClient client;
    private final String practiceUrl;

    public SimulationCatalogClient(
            RestClient.Builder builder,
            @Value("${practice.service-url:http://localhost:8087}") String practiceUrl
    ) {
        this.practiceUrl = practiceUrl;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(5000);
        this.client = builder.baseUrl(practiceUrl)
                .requestFactory(factory)
                .build();
    }

    public SimulationCatalogResponse get(String licenseClass, String bankVersion, String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw BusinessException.forbidden("Missing bearer token");
        }
        try {
            Envelope response = client.get()
                    .uri(uri -> {
                        var b = uri.path("/api/v1/simulations/catalog")
                                .queryParam("licenseClass", licenseClass);
                        if (bankVersion != null && !bankVersion.isBlank()) {
                            b.queryParam("bankVersion", bankVersion.trim());
                        }
                        return b.build();
                    })
                    .header("Authorization", authorization)
                    .retrieve()
                    .body(Envelope.class);

            if (response == null || !response.success() || response.data() == null
                    || response.data().bankVersion() == null || response.data().bankVersion().isBlank()
                    || response.data().chapters() == null || response.data().chapters().isEmpty()) {
                throw BusinessException.of("PRACTICE_RESPONSE",
                        "Invalid Practice simulation catalog", HttpStatus.BAD_GATEWAY);
            }
            return response.data();
        } catch (RestClientResponseException error) {
            log.warn("Practice simulation catalog call failed ({}) from {}: {}",
                    error.getStatusCode(), practiceUrl, error.getResponseBodyAsString());
            if (error.getStatusCode().value() == 400) {
                throw BusinessException.badRequest("Invalid license class or bankVersion");
            }
            if (error.getStatusCode().value() == 401 || error.getStatusCode().value() == 403) {
                throw BusinessException.forbidden("Cannot access Practice simulation catalog");
            }
            throw BusinessException.of("PRACTICE_UNAVAILABLE",
                    "Practice simulation catalog is unavailable", HttpStatus.BAD_GATEWAY);
        } catch (RestClientException error) {
            log.warn("Failed to connect to Practice simulation catalog at {}: {}", practiceUrl, error.getMessage());
            throw BusinessException.of("PRACTICE_UNAVAILABLE",
                    "Practice simulation catalog is unavailable", HttpStatus.BAD_GATEWAY);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Envelope(boolean success, SimulationCatalogResponse data) {}
}
