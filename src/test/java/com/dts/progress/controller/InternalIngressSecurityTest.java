package com.dts.progress.controller;

import com.dts.progress.config.JwtValidationProperties;
import com.dts.progress.config.SecurityConfig;
import com.dts.progress.security.InternalKeyValidator;
import com.dts.progress.security.JwtValidationFilter;
import com.dts.progress.service.LearnerStudyProgressService;
import com.dts.progress.service.QuestionLearningProjectionService;
import com.dts.progress.service.SimulationProgressProjectionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = {PracticeQuestionProgressIngressController.class},
        properties = {
                "jwt.access-secret=c2NyZWVuMTQtMTYtaHR0cC10ZXN0LWtleS1vbmx5LTMya2V5cy0wMDA=",
                "jwt.issuer=dts-identity-service",
                "progress.internal-key=rotated-strong-secret-key"
        }
)
@Import({SecurityConfig.class, JwtValidationFilter.class, InternalKeyValidator.class})
@EnableConfigurationProperties(JwtValidationProperties.class)
class InternalIngressSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private QuestionLearningProjectionService projectionService;

    @MockBean
    private SimulationProgressProjectionService simulationProjectionService;

    @MockBean
    private LearnerStudyProgressService learnerStudyProgressService;

    @Test
    void legacyDefaultInternalKeyIsRejected() throws Exception {
        UUID userId = UUID.randomUUID();
        mockMvc.perform(get("/internal/v1/practice/users/{userId}/bookmarks", userId)
                        .header("X-DTS-Internal-Key", "dts-internal-secret-progress-2024"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_AUTH_REQUIRED"));

        verifyNoInteractions(learnerStudyProgressService);
    }

    @Test
    void missingInternalKeyIsRejected() throws Exception {
        mockMvc.perform(post("/internal/v1/practice/question-progress")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_AUTH_REQUIRED"));

        verifyNoInteractions(projectionService);
    }

    @Test
    void configuredInternalKeyIsAccepted() throws Exception {
        UUID userId = UUID.randomUUID();
        when(learnerStudyProgressService.getAllBookmarks(userId, "B2")).thenReturn(List.of(10, 20));

        mockMvc.perform(get("/internal/v1/practice/users/{userId}/bookmarks", userId)
                        .header("X-DTS-Internal-Key", "rotated-strong-secret-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0]").value(10))
                .andExpect(jsonPath("$.data[1]").value(20));

        verify(learnerStudyProgressService).getAllBookmarks(userId, "B2");
    }

    @Test
    void simulationProgressInternalEndpointsRequireConfiguredKey() throws Exception {
        UUID userId = UUID.randomUUID();
        mockMvc.perform(post("/internal/v1/practice/simulation-progress")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_AUTH_REQUIRED"));

        mockMvc.perform(post("/internal/v1/practice/simulation-progress/backfill")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_AUTH_REQUIRED"));

        when(simulationProjectionService.listUserProgress(userId, "dts-simulation-120-video-v1"))
                .thenReturn(List.of());
        mockMvc.perform(get("/internal/v1/practice/users/{userId}/simulations/progress", userId)
                        .param("bankVersion", "dts-simulation-120-video-v1")
                        .header("X-DTS-Internal-Key", "rotated-strong-secret-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        verify(simulationProjectionService).listUserProgress(userId, "dts-simulation-120-video-v1");
    }
}
