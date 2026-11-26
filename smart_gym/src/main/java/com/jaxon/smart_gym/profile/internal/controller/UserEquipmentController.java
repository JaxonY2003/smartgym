package com.jaxon.smart_gym.profile.internal.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.ApiResponse;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;
import com.jaxon.smart_gym.profile.internal.dto.request.ReplaceUserEquipmentRequest;
import com.jaxon.smart_gym.profile.internal.dto.response.UserEquipmentResponse;
import com.jaxon.smart_gym.profile.internal.service.UserEquipmentService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/member/equipment")
public class UserEquipmentController {

    private final UserEquipmentService userEquipmentService;

    public UserEquipmentController(UserEquipmentService userEquipmentService) {
        this.userEquipmentService = userEquipmentService;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<UserEquipmentResponse>> get(
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest httpRequest) {
        UserEquipmentResponse data = userEquipmentService.getConfiguration(userId(jwt));
        return ResponseEntity.ok(ApiResponse.success(data, TraceIdUtils.get(httpRequest)));
    }

    @PutMapping
    public ResponseEntity<ApiResponse<UserEquipmentResponse>> replace(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody ReplaceUserEquipmentRequest request,
            HttpServletRequest httpRequest) {
        UserEquipmentResponse data = userEquipmentService.replaceConfiguration(userId(jwt), request);
        return ResponseEntity.ok(ApiResponse.success(data, TraceIdUtils.get(httpRequest)));
    }

    private Long userId(Jwt jwt) {
        try {
            long userId = Long.parseLong(jwt.getSubject());
            if (userId <= 0) {
                throw new IllegalArgumentException("无效用户 ID");
            }
            return userId;
        } catch (RuntimeException exception) {
            throw new BusinessException("AUTH_TOKEN_INVALID", "登录状态无效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
    }
}
