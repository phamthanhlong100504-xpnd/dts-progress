package com.dts.progress.controller;

import com.dts.progress.dto.response.ApiResponse;
import com.dts.progress.security.JwtUserDetails;
import com.dts.progress.service.SimulationLearningOverviewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping({
        "/api/v1/progress/simulations/learning-overview",
        "/v1/progress/simulations/learning-overview"
})
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "Simulation Learning Progress", description = "Tổng quan tiến độ học 120 tình huống mô phỏng")
@RequiredArgsConstructor
public class SimulationLearningOverviewController {

    private final SimulationLearningOverviewService service;

    @GetMapping
    @PreAuthorize("hasAuthority('PERM_simulations:read') or hasAuthority('PERM_progress:read')")
    @Operation(summary = "Lấy tổng quan tiến độ học 6 chương mô phỏng từ user_simulation_progress")
    public ResponseEntity<ApiResponse<Map<String, Object>>> read(
            @AuthenticationPrincipal JwtUserDetails user,
            @RequestParam String licenseClass,
            @RequestParam(required = false) String bankVersion,
            @RequestParam(required = false) Long watermark,
            @RequestHeader(value = "Authorization", required = false) String authorization
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(service.overview(user.userId(), licenseClass, bankVersion, authorization)));
    }
}
