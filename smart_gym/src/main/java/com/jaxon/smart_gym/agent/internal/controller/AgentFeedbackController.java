package com.jaxon.smart_gym.agent.internal.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jaxon.smart_gym.agent.internal.dto.AgentFeedbackResponse;
import com.jaxon.smart_gym.agent.internal.dto.SubmitAgentFeedbackRequest;
import com.jaxon.smart_gym.agent.internal.service.AgentFeedbackService;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.ApiResponse;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/agent/conversations")
@RequiredArgsConstructor
public class AgentFeedbackController {
    private final AgentFeedbackService feedbackService;

    @PostMapping("/{conversationId}/feedback")
    public ResponseEntity<ApiResponse<AgentFeedbackResponse>> submit(
            @PathVariable String conversationId,
            @Valid @RequestBody SubmitAgentFeedbackRequest request,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest httpRequest) {
        var data = feedbackService.submit(userId(jwt), conversationId, request);
        return ResponseEntity.ok(ApiResponse.success(data, TraceIdUtils.get(httpRequest)));
    }

    @GetMapping("/{conversationId}/messages/{messageId}/feedback")
    public ResponseEntity<ApiResponse<AgentFeedbackResponse>> get(
            @PathVariable String conversationId,
            @PathVariable String messageId,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest httpRequest) {
        return ResponseEntity.ok(ApiResponse.success(
                feedbackService.get(userId(jwt), conversationId, messageId), TraceIdUtils.get(httpRequest)));
    }

    private Long userId(Jwt jwt) {
        try {
            return Long.valueOf(jwt.getSubject());
        } catch (RuntimeException exception) {
            throw new BusinessException("AUTH_TOKEN_INVALID", "登录状态无效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
    }
}
