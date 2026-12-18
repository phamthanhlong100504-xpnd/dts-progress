package com.dts.progress.controller;

import com.dts.progress.dto.event.PracticeQuestionProgressEvent;
import com.dts.progress.dto.event.SimulationProgressSyncEvent;
import com.dts.progress.dto.response.ApiResponse;
import com.dts.progress.dto.response.LearnerProgressModels;
import com.dts.progress.dto.response.SimulationProgressSummaryItem;
import com.dts.progress.exception.BusinessException;
import com.dts.progress.security.InternalKeyValidator;
import com.dts.progress.service.LearnerStudyProgressService;
import com.dts.progress.service.QuestionLearningProjectionService;
import com.dts.progress.service.SimulationProgressProjectionService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/practice")
@RequiredArgsConstructor
public class PracticeQuestionProgressIngressController {

    private final QuestionLearningProjectionService projectionService;
    private final SimulationProgressProjectionService simulationProjectionService;
    private final LearnerStudyProgressService progressService;
    private final ObjectMapper objectMapper;
    private final InternalKeyValidator internalKeyValidator;

    @PostMapping("/question-progress")
    public ApiResponse<Map<String, Boolean>> receive(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false)
            String providedKey,
            @RequestBody String body
    ) {
        internalKeyValidator.validate(providedKey);

        PracticeQuestionProgressEvent event;
        try {
            event = objectMapper.readValue(body, PracticeQuestionProgressEvent.class);
        } catch (JsonProcessingException error) {
            throw BusinessException.badRequest("Invalid question progress event");
        }
        projectionService.apply(event);
        return ApiResponse.ok(Map.of("accepted", true));
    }

    @GetMapping("/users/{userId}/question-events")
    public ApiResponse<List<UUID>> receipts(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false) String providedKey,
            @PathVariable UUID userId, @RequestParam String licenseClass,
            @RequestParam String bankVersion, @RequestParam List<UUID> ids) {
        internalKeyValidator.validate(providedKey);
        return ApiResponse.ok(projectionService.received(userId, licenseClass, bankVersion, ids));
    }

    @GetMapping("/users/{userId}/wrong-questions")
    public ApiResponse<List<LearnerProgressModels.WrongItem>> getWrongQuestions(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false) String providedKey,
            @PathVariable UUID userId,
            @RequestParam(defaultValue = "B2") String licenseClass
    ) {
        internalKeyValidator.validate(providedKey);
        return ApiResponse.ok(progressService.getWrongOverview(userId, licenseClass).questions());
    }

    @GetMapping("/users/{userId}/critical-overview")
    public ApiResponse<LearnerProgressModels.CriticalOverview> getCriticalOverview(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false) String providedKey,
            @PathVariable UUID userId,
            @RequestParam(defaultValue = "B2") String licenseClass
    ) {
        internalKeyValidator.validate(providedKey);
        return ApiResponse.ok(progressService.getCriticalOverview(userId, licenseClass));
    }

    @GetMapping("/users/{userId}/bookmarks")
    public ApiResponse<List<Integer>> getBookmarks(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false) String providedKey,
            @PathVariable UUID userId,
            @RequestParam(defaultValue = "B2") String licenseClass
    ) {
        internalKeyValidator.validate(providedKey);
        return ApiResponse.ok(progressService.getAllBookmarks(userId, licenseClass));
    }

    @GetMapping("/users/{userId}/chapters/overview")
    public ApiResponse<LearnerProgressModels.ChapterOverview> getChapterOverview(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false) String providedKey,
            @PathVariable UUID userId,
            @RequestParam(defaultValue = "B2") String licenseClass
    ) {
        internalKeyValidator.validate(providedKey);
        return ApiResponse.ok(progressService.getChapterOverview(userId, licenseClass));
    }

    @PostMapping("/simulation-progress/mp4-v2")
    public ApiResponse<Map<String, Boolean>> simulationSnapshot(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false) String key,
            @RequestBody String body) {
        internalKeyValidator.validate(key);
        try {
            var snapshot = objectMapper.readValue(body, SimulationProgressProjectionService.Snapshot.class);
            return ApiResponse.ok(Map.of("accepted", simulationProjectionService.applySnapshot(snapshot)));
        } catch (JsonProcessingException ex) {
            throw BusinessException.badRequest("Invalid simulation snapshot");
        }
    }

    @GetMapping("/simulation-progress/mp4-v2/marked-users")
    public ApiResponse<List<UUID>> markedSimulationUsers(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false) String key,
            @RequestParam(value = "after", required = false) UUID after) {
        internalKeyValidator.validate(key);
        return ApiResponse.ok(simulationProjectionService.markedUsers(after));
    }

    @PostMapping("/simulation-progress")
    public ApiResponse<Map<String, Boolean>> receiveSimulationProgress(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false) String providedKey,
            @RequestBody String body
    ) {
        internalKeyValidator.validate(providedKey);

        SimulationProgressSyncEvent event;
        try {
            event = objectMapper.readValue(body, SimulationProgressSyncEvent.class);
        } catch (JsonProcessingException error) {
            throw BusinessException.badRequest("Invalid simulation progress event");
        }
        simulationProjectionService.apply(event);
        return ApiResponse.ok(Map.of("accepted", true));
    }

    @PostMapping("/simulation-progress/backfill")
    public ApiResponse<Map<String, Object>> backfillSimulationProgress(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false) String providedKey,
            @RequestBody String body
    ) {
        internalKeyValidator.validate(providedKey);

        SimulationProgressSyncEvent.BackfillRequest request;
        try {
            request = objectMapper.readValue(body, SimulationProgressSyncEvent.BackfillRequest.class);
        } catch (JsonProcessingException error) {
            throw BusinessException.badRequest("Invalid simulation backfill payload");
        }
        int applied = simulationProjectionService.applyBackfill(request != null ? request.items() : List.of());
        return ApiResponse.ok(Map.of("accepted", true, "applied", applied));
    }

    @GetMapping("/users/{userId}/simulations/progress")
    public ApiResponse<List<SimulationProgressSummaryItem>> getSimulationProgress(
            @RequestHeader(value = "X-DTS-Internal-Key", required = false) String providedKey,
            @PathVariable UUID userId,
            @RequestParam String bankVersion
    ) {
        internalKeyValidator.validate(providedKey);
        return ApiResponse.ok(simulationProjectionService.listUserProgress(userId, bankVersion));
    }
}
