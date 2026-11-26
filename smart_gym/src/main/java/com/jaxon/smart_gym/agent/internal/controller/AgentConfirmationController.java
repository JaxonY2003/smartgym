package com.jaxon.smart_gym.agent.internal.controller;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunRequest;
import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunResponse;
import com.jaxon.smart_gym.agent.internal.service.AgentConfirmationService;
import com.jaxon.smart_gym.agent.internal.service.AgentConfirmationService.Outcome;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.ApiResponse;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/agent/runs")
@Validated
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "smartgym.agent.confirmation", name = "enabled", havingValue = "true", matchIfMissing = false)
public class AgentConfirmationController {

    private final AgentConfirmationService confirmationService;

    @PostMapping("/{runId}/confirm")
    public ResponseEntity<ApiResponse<ConfirmRunResponse>> confirm(
            @PathVariable @NotBlank @Size(max = 64) String runId,

            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 128) String idempotencyKey,

            @Valid @RequestBody ConfirmRunRequest request,

            @AuthenticationPrincipal Jwt jwt,

            HttpServletRequest httpRequest) {

        String traceId = TraceIdUtils.get(httpRequest);

        /*
         * 通过 Spring 注入的 Service 代理调用。
         * decide() 返回时，事务已完成提交。
         */
        Outcome outcome = confirmationService.decide(userId(jwt), runId, request, idempotencyKey, traceId);

        ApiResponse<ConfirmRunResponse> body;

        if (outcome.httpStatus().is2xxSuccessful()) {
            body = ApiResponse.success(
                    outcome.message(),
                    outcome.data(),
                    traceId);
        } else {
            body = ApiResponse.failure(outcome.code(), outcome.message(), outcome.data(), traceId);
        }

        return ResponseEntity.status(outcome.httpStatus()).body(body);

    }

    private Long userId(Jwt jwt) {
        try {
            return Long.valueOf(jwt.getSubject());
        } catch (RuntimeException exception) {
            throw new BusinessException(
                    "AUTH_TOKEN_INVALID",
                    "登录状态无效，请重新登录",
                    org.springframework.http.HttpStatus.UNAUTHORIZED);
        }
    }

}
