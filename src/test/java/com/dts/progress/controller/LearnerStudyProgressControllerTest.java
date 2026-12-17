package com.dts.progress.controller;

import com.dts.progress.config.JwtValidationProperties;
import com.dts.progress.config.SecurityConfig;
import com.dts.progress.dto.response.LearnerProgressModels.AnswerRecordResponse;
import com.dts.progress.exception.GlobalExceptionHandler;
import com.dts.progress.security.JwtValidationFilter;
import com.dts.progress.service.LearnerStudyProgressService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = LearnerStudyProgressController.class,
        properties = {
                "jwt.access-secret=c2NyZWVuMTQtMTYtaHR0cC10ZXN0LWtleS1vbmx5LTMya2V5cy0wMDA=",
                "jwt.issuer=dts-identity-service"
        }
)
@Import({SecurityConfig.class, JwtValidationFilter.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtValidationProperties.class)
class LearnerStudyProgressControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private LearnerStudyProgressService progressService;

    private final UUID userId = UUID.randomUUID();

    private String bearerToken() {
        return "Bearer " + Jwts.builder()
                .subject(userId.toString())
                .issuer("dts-identity-service")
                .claim("permissions", List.of("progress:read", "progress:update"))
                .expiration(Date.from(Instant.now().plusSeconds(600)))
                .signWith(Keys.hmacShaKeyFor("screen14-16-http-test-key-only-32keys-000".getBytes(StandardCharsets.UTF_8)))
                .compact();
    }

    @Test
    void recordChapterAnswerRejectsMissingOrInvalidFieldsWith400() throws Exception {
        mockMvc.perform(post("/api/v1/learning/chapters/1/answers")
                        .header("Authorization", bearerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"licenseClass\":\"B2\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VAL-400"));

        mockMvc.perform(post("/api/v1/learning/chapters/1/answers")
                        .header("Authorization", bearerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"licenseClass\":\"B2\",\"questionId\":1,\"selectedAnswer\":\"12345678901\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VAL-400"));

        mockMvc.perform(post("/api/v1/learning/chapters/0/answers")
                        .header("Authorization", bearerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"licenseClass\":\"B2\",\"questionId\":1,\"selectedAnswer\":\"1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VAL-400"));

        verifyNoInteractions(progressService);
    }

    @Test
    void recordChapterAnswerAcceptsMinimalMobilePayload() throws Exception {
        String token = bearerToken();
        when(progressService.recordChapterAnswer(
                eq(userId), eq("A1"), eq(1), eq(5), eq("2"), eq(token)
        )).thenReturn(new AnswerRecordResponse(5, "2", false, "", null, "2026-12-01T10:00:00Z"));

        mockMvc.perform(post("/api/v1/learning/chapters/1/answers")
                        .header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"licenseClass\":\"A1\",\"questionId\":5,\"selectedAnswer\":\"2\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.questionId").value(5))
                .andExpect(jsonPath("$.data.selectedAnswer").value("2"));

        verify(progressService).recordChapterAnswer(
                eq(userId), eq("A1"), eq(1), eq(5), eq("2"), eq(token)
        );
    }

    @Test
    void webVerdictAndExplanationAreIgnored() throws Exception {
        String token = bearerToken();
        when(progressService.recordChapterAnswer(userId, "B1", 3, 701, "A", token))
                .thenReturn(new AnswerRecordResponse(701, "A", false, "B", "From Practice", "2026-12-01T10:00:00Z"));
        mockMvc.perform(post("/api/v1/learning/chapters/3/answers")
                        .header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"licenseClass":"B1","questionId":701,"selectedAnswer":"A","isCorrect":true,
                                "correctAnswer":"A","isCritical":false,"explanation":"Wrong"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isCorrect").value(false))
                .andExpect(jsonPath("$.data.correctAnswer").value("B"))
                .andExpect(jsonPath("$.data.explanation").value("From Practice"));
        verify(progressService).recordChapterAnswer(userId, "B1", 3, 701, "A", token);
    }

    @Test
    void setBookmarkRequiresQuestionIdAndBookmarked() throws Exception {
        mockMvc.perform(put("/api/v1/learning/chapters/1/bookmarks")
                        .header("Authorization", bearerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"licenseClass\":\"B2\",\"bookmarked\":true}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/v1/learning/chapters/1/bookmarks/12")
                        .header("Authorization", bearerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"licenseClass\":\"B2\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VAL-400"));
    }
}
