package com.jaxon.smart_gym.admin.internal.controller;

import java.time.LocalDate;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import com.jaxon.smart_gym.admin.internal.domain.AdminKnowledgeStatus;
import com.jaxon.smart_gym.admin.internal.domain.AdminRole;
import com.jaxon.smart_gym.admin.internal.domain.AdminUserStatus;
import com.jaxon.smart_gym.admin.internal.dto.request.CatalogStatusRequest;
import com.jaxon.smart_gym.admin.internal.dto.request.CreateCatalogItemRequest;
import com.jaxon.smart_gym.admin.internal.dto.request.CreateKnowledgeDocumentRequest;
import com.jaxon.smart_gym.admin.internal.dto.request.CreateKnowledgeSourceRequest;
import com.jaxon.smart_gym.admin.internal.dto.request.KnowledgeStatusRequest;
import com.jaxon.smart_gym.admin.internal.dto.request.RolesRequest;
import com.jaxon.smart_gym.admin.internal.dto.request.UserStatusRequest;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminCatalogItemResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminKnowledgeDetailResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminKnowledgeDocumentResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminKnowledgeSourceResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminRunDetailResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminRunResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminToolCallResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminUserResponse;
import com.jaxon.smart_gym.admin.internal.service.AdminCatalogService;
import com.jaxon.smart_gym.admin.internal.service.AdminKnowledgeService;
import com.jaxon.smart_gym.admin.internal.service.AdminRunService;
import com.jaxon.smart_gym.admin.internal.service.AdminUserService;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.agent.internal.service.KnowledgeRetriever;
import com.jaxon.smart_gym.common.response.ApiResponse;
import com.jaxon.smart_gym.common.response.PageResponse;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;

@RestController
@Validated
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminController {

    private final AdminUserService users;
    private final AdminCatalogService catalogs;
    private final AdminRunService runs;
    private final AdminKnowledgeService knowledge;
    private final KnowledgeRetriever search;

    @GetMapping("/users")
    public ApiResponse<PageResponse<AdminUserResponse>> users(
            @RequestParam(required = false) @Size(max = 128) String keyword,
            @RequestParam(required = false) AdminRole role,
            @RequestParam(required = false) AdminUserStatus status,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
            HttpServletRequest request) {
        return ok(users.list(keyword, role, status, page, pageSize), request);
    }

    @GetMapping("/users/{id}")
    public ApiResponse<AdminUserResponse> user(@PathVariable @Positive long id, HttpServletRequest request) {
        return ok(users.get(id), request);
    }

    @PatchMapping("/users/{id}/status")
    public ApiResponse<AdminUserResponse> userStatus(@AuthenticationPrincipal Jwt jwt,
            @PathVariable @Positive long id, @Valid @RequestBody UserStatusRequest input, HttpServletRequest request) {
        return ok(users.status(actor(jwt), id, input.status(), input.reason(), TraceIdUtils.get(request)), request);
    }

    @PatchMapping("/users/{id}/roles")
    public ApiResponse<AdminUserResponse> userRoles(@AuthenticationPrincipal Jwt jwt,
            @PathVariable @Positive long id, @Valid @RequestBody RolesRequest input, HttpServletRequest request) {
        return ok(users.roles(actor(jwt), id, input.roles(), TraceIdUtils.get(request)), request);
    }

    @GetMapping("/catalog/{catalog}")
    public ApiResponse<PageResponse<AdminCatalogItemResponse>> catalog(
            @PathVariable AdminCatalogService.Catalog catalog,
            @RequestParam(required = false) @Size(max = 128) String keyword,
            @RequestParam(required = false) @Size(max = 24) String status,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
            HttpServletRequest request) {
        return ok(catalogs.list(catalog, keyword, status, page, pageSize), request);
    }

    @PostMapping("/catalog/{catalog}")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AdminCatalogItemResponse> createCatalogItem(@AuthenticationPrincipal Jwt jwt,
            @PathVariable AdminCatalogService.Catalog catalog, @Valid @RequestBody CreateCatalogItemRequest input,
            HttpServletRequest request) {
        return ok(catalogs.create(actor(jwt), catalog, input, TraceIdUtils.get(request)), request);
    }

    @GetMapping("/catalog/FOODS/allergens")
    public ApiResponse<List<AdminCatalogService.AllergenOption>> catalogAllergens(HttpServletRequest request) {
        return ok(catalogs.allergens(), request);
    }

    @PatchMapping("/catalog/{catalog}/{id}/status")
    public ApiResponse<AdminCatalogItemResponse> catalogStatus(@AuthenticationPrincipal Jwt jwt,
            @PathVariable AdminCatalogService.Catalog catalog, @PathVariable @Positive long id,
            @Valid @RequestBody CatalogStatusRequest input, HttpServletRequest request) {
        return ok(catalogs.status(actor(jwt), catalog, id, input.status(), input.reason(), TraceIdUtils.get(request)),
                request);
    }

    @GetMapping("/agent/runs")
    public ApiResponse<PageResponse<AdminRunResponse>> runs(
            @RequestParam(required = false) @Positive Long userId,
            @RequestParam(required = false) AgentRunStatus status,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
            HttpServletRequest request) {
        return ok(runs.runs(userId, status, from, to, page, pageSize), request);
    }

    @GetMapping("/agent/runs/{runId}")
    public ApiResponse<AdminRunDetailResponse> run(@PathVariable @Size(max = 64) String runId,
            HttpServletRequest request) {
        return ok(runs.detail(runId), request);
    }

    @GetMapping("/agent/tool-calls")
    public ApiResponse<PageResponse<AdminToolCallResponse>> tools(
            @RequestParam(required = false) @Size(max = 128) String toolName,
            @RequestParam(required = false) @Size(max = 64) String runId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
            HttpServletRequest request) {
        return ok(runs.tools(toolName, runId, page, pageSize), request);
    }

    @GetMapping("/knowledge/documents")
    public ApiResponse<PageResponse<AdminKnowledgeDocumentResponse>> documents(
            @RequestParam(required = false) @Size(max = 64) String documentType,
            @RequestParam(required = false) AdminKnowledgeStatus status,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
            HttpServletRequest request) {
        return ok(knowledge.list(documentType, status, page, pageSize), request);
    }

    @GetMapping("/knowledge/documents/{id}")
    public ApiResponse<AdminKnowledgeDetailResponse> document(@PathVariable @Positive long id,
            HttpServletRequest request) {
        return ok(knowledge.detail(id), request);
    }

    @PatchMapping("/knowledge/documents/{id}/status")
    public ApiResponse<AdminKnowledgeDocumentResponse> knowledgeStatus(@AuthenticationPrincipal Jwt jwt,
            @PathVariable @Positive long id, @Valid @RequestBody KnowledgeStatusRequest input,
            HttpServletRequest request) {
        return ok(knowledge.status(actor(jwt), id, input.status(), input.reason(), TraceIdUtils.get(request)), request);
    }

    @GetMapping("/knowledge/search")
    public ApiResponse<List<KnowledgeRetriever.Hit>> search(@RequestParam @NotBlank @Size(max = 500) String q,
            HttpServletRequest request) {
        return ok(search.findForQuestion(q), request);
    }

    @PostMapping("/knowledge/documents")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AdminKnowledgeDocumentResponse> createKnowledgeDocument(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreateKnowledgeDocumentRequest input,
            HttpServletRequest request) {
        var document = knowledge.createDraft(actor(jwt), input, TraceIdUtils.get(request));

        return ok(document, request);
    }

    @GetMapping("/knowledge/sources")
    public ApiResponse<List<AdminKnowledgeSourceResponse>> knowledgeSources(
            HttpServletRequest request) {
        return ok(knowledge.listSources(), request);
    }

    @PostMapping("/knowledge/sources")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AdminKnowledgeSourceResponse> createKnowledgeSource(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreateKnowledgeSourceRequest input,
            HttpServletRequest request) {
        return ok(knowledge.createSource(actor(jwt), input, TraceIdUtils.get(request)), request);
    }

    private static <T> ApiResponse<T> ok(T data, HttpServletRequest request) {
        return ApiResponse.success(data, TraceIdUtils.get(request));
    }

    private static long actor(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }
}
