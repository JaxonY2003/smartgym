package com.jaxon.smart_gym.admin.internal.controller;

import com.jaxon.smart_gym.agent.internal.service.KnowledgeVectors;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.ApiResponse;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Positive;

import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequestMapping("/api/v1/admin/knowledge/documents")
public class AdminKnowledgeEmbeddingController {

    private final KnowledgeVectors vectors;

    public AdminKnowledgeEmbeddingController(KnowledgeVectors vectors) {
        this.vectors = vectors;
    }

    @PostMapping("/{id}/embeddings")
    public ApiResponse<KnowledgeVectors.BackfillResult> backfill(@PathVariable @Positive long id,
            HttpServletRequest request) {
        if (!vectors.enabled()) {
            throw new BusinessException(
                    "KNOWLEDGE_EMBEDDING_DISABLED",
                    "知识向量未配置",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
        try {
            return ApiResponse.success(vectors.backfill(id), TraceIdUtils.get(request));
        } catch (KnowledgeVectors.EmbeddingFailure failure) {
            throw new BusinessException(
                    "KNOWLEDGE_EMBEDDING_FAILED",
                    "向量生成失败，请检查模型配置后重试",
                    HttpStatus.BAD_GATEWAY);
        }

    }

}
