package com.jaxon.smart_gym.agent.internal.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Component;

import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunRequest;

import tools.jackson.databind.json.JsonMapper;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class ConfirmationRequestFingerprint {

    private static final int VERSION = 1;

    private static final String RUN_PATH_PREFIX = "/api/v1/agent/runs/";

    private final JsonMapper jsonMapper;

    public PreparedRequest prepare(
            String runId,
            ConfirmRunRequest request) {

        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("runId 不能为空");
        }

        Objects.requireNonNull(request, "request 不能为空");
        Objects.requireNonNull(
                request.accepted(),
                "accepted 不能为空");
        Objects.requireNonNull(
                request.draftType(),
                "draftType 不能为空");

        /*
         * 指纹与实际执行使用同一份规范化请求。
         * 避免指纹认为参数相同，业务实际却使用不同内容。
         */
        String normalizedComment = request.comment() == null
                ? null
                : request.comment().trim();

        ConfirmRunRequest normalizedRequest = new ConfirmRunRequest(
                request.accepted(),
                request.draftType(),
                normalizedComment);

        String requestPath = RUN_PATH_PREFIX + runId + "/confirm";

        /*
         * 显式指定字段和顺序。
         * 不对前端原始 JSON 字符串直接计算哈希。
         */
        Map<String, Object> payload = new LinkedHashMap<>();

        payload.put("version", VERSION);
        payload.put("method", "POST");
        payload.put("path", requestPath);
        payload.put("accepted", normalizedRequest.accepted());
        payload.put(
                "draftType",
                normalizedRequest.draftType().name());
        payload.put(
                "comment",
                normalizedRequest.comment());

        String canonicalJson = jsonMapper.writeValueAsString(payload);

        return new PreparedRequest(
                requestPath,
                sha256(canonicalJson),
                normalizedRequest);
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");

            byte[] bytes = digest.digest(
                    value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                    "当前 Java 环境不支持 SHA-256",
                    exception);

        }
    }

    public record PreparedRequest(
            String requestPath,
            String requestHash,
            ConfirmRunRequest request) {
    }

}
