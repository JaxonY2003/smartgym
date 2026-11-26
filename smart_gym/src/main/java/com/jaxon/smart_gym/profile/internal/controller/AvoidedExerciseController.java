package com.jaxon.smart_gym.profile.internal.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.oauth2.jwt.Jwt;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.ApiResponse;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;
import com.jaxon.smart_gym.profile.internal.service.AvoidedExerciseService;

import jakarta.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/api/v1/member/preferences/avoided-exercises")
public class AvoidedExerciseController {

    private final AvoidedExerciseService service;

    public AvoidedExerciseController(AvoidedExerciseService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<AvoidedExerciseService.Item>> list(
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        return ApiResponse.success(
                service.list(userId(jwt)), TraceIdUtils.get(request));
    }

    @PutMapping("/{exerciseId}")
    public ApiResponse<Void> add(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long exerciseId,
            HttpServletRequest request) {
        service.add(userId(jwt), exerciseId);
        return ApiResponse.success(TraceIdUtils.get(request));
    }

    @DeleteMapping("/{exerciseId}")
    public ApiResponse<Void> remove(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long exerciseId,
            HttpServletRequest request) {
        service.remove(userId(jwt), exerciseId);
        return ApiResponse.success(TraceIdUtils.get(request));
    }

    private static long userId(Jwt jwt) {
        if (jwt != null) {
            try {
                long id = Long.parseLong(jwt.getSubject());
                if (id > 0)
                    return id;
            } catch (NumberFormatException ignored) {
                // 登录主体无法映射到内部用户 ID。
            }
        }
        throw new BusinessException(
                "AUTH_TOKEN_INVALID", "登录状态无效，请重新登录",
                HttpStatus.UNAUTHORIZED);
    }

}
