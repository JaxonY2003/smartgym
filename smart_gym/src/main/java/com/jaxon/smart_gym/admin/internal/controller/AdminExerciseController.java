package com.jaxon.smart_gym.admin.internal.controller;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import com.jaxon.smart_gym.admin.internal.dto.request.ReviewExerciseRequest;
import com.jaxon.smart_gym.admin.internal.dto.request.SaveExerciseRequest;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminExerciseResponse;
import com.jaxon.smart_gym.admin.internal.service.AdminExerciseService;
import com.jaxon.smart_gym.common.response.ApiResponse;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/admin/exercises")
@RequiredArgsConstructor
@Validated
public class AdminExerciseController {
    private final AdminExerciseService exercises;

    @GetMapping("/{id}")
    public ApiResponse<AdminExerciseResponse> detail(@PathVariable @Positive long id, HttpServletRequest request) {
        return ApiResponse.success(exercises.detail(id), TraceIdUtils.get(request));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AdminExerciseResponse> create(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody SaveExerciseRequest input, HttpServletRequest request) {
        return ApiResponse.success(exercises.create(Long.parseLong(jwt.getSubject()), input, TraceIdUtils.get(request)),
                TraceIdUtils.get(request));
    }

    @PutMapping("/{id}")
    public ApiResponse<AdminExerciseResponse> update(@AuthenticationPrincipal Jwt jwt, @PathVariable @Positive long id,
            @Valid @RequestBody SaveExerciseRequest input, HttpServletRequest request) {
        return ApiResponse.success(exercises.update(Long.parseLong(jwt.getSubject()), id, input, TraceIdUtils.get(request)),
                TraceIdUtils.get(request));
    }

    @PutMapping("/{id}/agent-eligibility")
    public ApiResponse<AdminExerciseResponse> review(@AuthenticationPrincipal Jwt jwt, @PathVariable @Positive long id,
            @Valid @RequestBody ReviewExerciseRequest input, HttpServletRequest request) {
        return ApiResponse.success(exercises.review(Long.parseLong(jwt.getSubject()), id, input, TraceIdUtils.get(request)),
                TraceIdUtils.get(request));
    }
}
