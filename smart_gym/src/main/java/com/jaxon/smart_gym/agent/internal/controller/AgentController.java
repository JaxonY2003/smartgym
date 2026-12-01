package com.jaxon.smart_gym.agent.internal.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.jaxon.smart_gym.agent.internal.domain.AgentConversationResponse;
import com.jaxon.smart_gym.agent.internal.domain.AgentConversationStatus;
import com.jaxon.smart_gym.agent.internal.domain.CreateConversationRequest;
import com.jaxon.smart_gym.agent.internal.dto.AgentMessageCursorResponse;
import com.jaxon.smart_gym.agent.internal.dto.AgentMessageResponse;
import com.jaxon.smart_gym.agent.internal.dto.AgentRunDetailResponse;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest;
import com.jaxon.smart_gym.agent.internal.service.AgentConversationService;
import com.jaxon.smart_gym.agent.internal.service.AgentMessageService;
import com.jaxon.smart_gym.agent.internal.service.AgentRunService;
import com.jaxon.smart_gym.agent.internal.service.AgentStreamService;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.ApiResponse;
import com.jaxon.smart_gym.common.response.PageResponse;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1/agent")
@Validated
public class AgentController {

    private final AgentConversationService conversationService;
    private final AgentMessageService messageService;
    private final AgentRunService runService;
    private final AgentStreamService streamService;

    public AgentController(
            AgentConversationService conversationService,
            AgentMessageService messageService,
            AgentRunService runService,
            AgentStreamService streamService) {
        this.conversationService = conversationService;
        this.messageService = messageService;
        this.runService = runService;
        this.streamService = streamService;
    }

    @PostMapping("/conversations")
    public ResponseEntity<ApiResponse<AgentConversationResponse>> createConversation(
            @Valid @RequestBody CreateConversationRequest request,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest httpRequest) {
        Long userId = userId(jwt);

        AgentConversationResponse data = conversationService.create(userId, request);

        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(ApiResponse.success(data, TraceIdUtils.get(httpRequest)));
    }

    @GetMapping("/conversations")
    public ResponseEntity<ApiResponse<PageResponse<AgentConversationResponse>>> listConversations(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize,
            @RequestParam(defaultValue = "ACTIVE") AgentConversationStatus status,
            HttpServletRequest httpRequest) {

        Long userId = userId(jwt);

        PageResponse<AgentConversationResponse> data = conversationService.list(userId, page, pageSize, status);

        return ResponseEntity.ok(ApiResponse.success(data, TraceIdUtils.get(httpRequest)));
    }

    @GetMapping("/conversations/{conversationId}")
    public ResponseEntity<ApiResponse<AgentConversationResponse>> getConversation(
            @PathVariable String conversationId,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest httpRequest) {

        Long userId = userId(jwt);

        AgentConversationResponse data = conversationService.getOwnedConversation(
                userId,
                conversationId);

        return ResponseEntity.ok(
                ApiResponse.success(
                        data,
                        TraceIdUtils.get(httpRequest)));
    }

    @PatchMapping("/conversations/{conversationId}/title")
    public ResponseEntity<ApiResponse<AgentConversationResponse>> renameConversation(
            @PathVariable String conversationId,
            @Valid @RequestBody RenameConversationRequest request,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest httpRequest) {
        var data = conversationService.rename(userId(jwt), conversationId, request.title());
        return ResponseEntity.ok(ApiResponse.success(data, TraceIdUtils.get(httpRequest)));
    }

    public record RenameConversationRequest(
            @NotBlank(message = "请输入会话标题") @Size(max = 255, message = "会话标题不能超过 255 个字符") String title) {
        public RenameConversationRequest {
            if (title != null) {
                title = title.strip();
            }
        }
    }

    @PatchMapping("/conversations/{conversationId}/status")
    public ResponseEntity<ApiResponse<AgentConversationResponse>> updateConversationStatus(
            @PathVariable String conversationId,
            @Valid @RequestBody UpdateConversationStatusRequest request,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest httpRequest) {
        var data = conversationService.updateStatus(userId(jwt), conversationId, request.status());
        return ResponseEntity.ok(ApiResponse.success(data, TraceIdUtils.get(httpRequest)));
    }

    @DeleteMapping("/conversations/{conversationId}")
    public ResponseEntity<Void> deleteConversation(@PathVariable String conversationId,
            @AuthenticationPrincipal Jwt jwt) {
        conversationService.delete(userId(jwt), conversationId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/conversations/{conversationId}/workout-revision")
    public ResponseEntity<ApiResponse<Void>> dismissWorkoutRevision(@PathVariable String conversationId,
            @AuthenticationPrincipal Jwt jwt, HttpServletRequest httpRequest) {
        conversationService.dismissWorkoutRevision(userId(jwt), conversationId);
        return ResponseEntity.ok(ApiResponse.success(null, TraceIdUtils.get(httpRequest)));
    }

    public record UpdateConversationStatusRequest(@NotNull AgentConversationStatus status) {
    }

    @GetMapping(value = "/conversations/{conversationId}/messages", params = "!pagination")
    public ResponseEntity<ApiResponse<PageResponse<AgentMessageResponse>>> listMessages(
            @PathVariable String conversationId,
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "50") long pageSize,
            HttpServletRequest httpRequest) {

        PageResponse<AgentMessageResponse> data = messageService.listMessages(
                userId(jwt),
                conversationId,
                page,
                pageSize);

        return ResponseEntity.ok(
                ApiResponse.success(
                        data,
                        TraceIdUtils.get(httpRequest)));
    }

    @GetMapping(value = "/conversations/{conversationId}/messages", params = "pagination=cursor")
    public ResponseEntity<ApiResponse<AgentMessageCursorResponse>> listMessagesByCursor(
            @PathVariable String conversationId,
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) Integer beforeSequenceNo,
            @RequestParam(defaultValue = "50") long pageSize,
            HttpServletRequest httpRequest) {

        AgentMessageCursorResponse data = messageService.listMessagesByCursor(
                userId(jwt),
                conversationId,
                beforeSequenceNo,
                pageSize);

        return ResponseEntity.ok(
                ApiResponse.success(
                        data,
                        TraceIdUtils.get(httpRequest)));
    }

    @GetMapping("/runs/{runId}")
    public ResponseEntity<ApiResponse<AgentRunDetailResponse>> getRun(
            @PathVariable String runId,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest httpRequest) {

        AgentRunDetailResponse data = runService.getDetail(userId(jwt), runId);

        return ResponseEntity.ok(
                ApiResponse.success(
                        data,
                        TraceIdUtils.get(httpRequest)));
    }

    @PostMapping(value = "/conversations/{conversationId}/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> sendMessage(
            @PathVariable String conversationId,
            @Valid @RequestBody SendMessageRequest request,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest httpRequest) {

        SseEmitter emitter = streamService.open(
                userId(jwt),
                conversationId,
                request,
                TraceIdUtils.get(httpRequest));

        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header("Cache-Control", "no-cache")
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    private Long userId(Jwt jwt) {
        try {
            return Long.valueOf(jwt.getSubject());
        } catch (RuntimeException exception) {
            throw new BusinessException(
                    "AUTH_TOKEN_INVALID",
                    "登录状态无效，请重新登录",
                    HttpStatus.UNAUTHORIZED);
        }
    }

}
