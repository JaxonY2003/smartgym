package com.jaxon.smart_gym.admin.internal.controller;

import java.time.Instant;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import com.jaxon.smart_gym.common.response.ApiResponse;
import com.jaxon.smart_gym.common.trace.TraceIdUtils;
import com.jaxon.smart_gym.media.internal.MediaAssetService;

@RestController
@Validated
@RequestMapping("/api/v1/admin")
public class AdminMediaController {
    private final MediaAssetService media;
    public AdminMediaController(MediaAssetService media) { this.media = media; }

    @PostMapping(value = "/media/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<MediaAssetService.UploadedImage> upload(@AuthenticationPrincipal Jwt jwt,
            @RequestParam("file") MultipartFile file, @RequestParam String purpose, HttpServletRequest request) {
        return ApiResponse.success(media.upload(Long.parseLong(jwt.getSubject()), file, purpose, TraceIdUtils.get(request)), TraceIdUtils.get(request));
    }

    @PutMapping("/catalog/{catalog}/{id}/cover")
    public ApiResponse<CoverResponse> setCover(@AuthenticationPrincipal Jwt jwt, @PathVariable String catalog, @PathVariable @Positive long id,
            @Valid @RequestBody CoverRequest input, HttpServletRequest request) {
        var cover = media.bindCover(Long.parseLong(jwt.getSubject()), MediaAssetService.CoverTarget.forCatalog(catalog), id, input.assetId(), TraceIdUtils.get(request));
        return ApiResponse.success(new CoverResponse(input.assetId(), cover.coverUrl(), cover.coverUrlExpiresAt()), TraceIdUtils.get(request));
    }

    @DeleteMapping("/catalog/{catalog}/{id}/cover")
    public ApiResponse<CoverResponse> removeCover(@AuthenticationPrincipal Jwt jwt, @PathVariable String catalog, @PathVariable @Positive long id, HttpServletRequest request) {
        media.bindCover(Long.parseLong(jwt.getSubject()), MediaAssetService.CoverTarget.forCatalog(catalog), id, null, TraceIdUtils.get(request));
        return ApiResponse.success(new CoverResponse(null, null, null), TraceIdUtils.get(request));
    }

    public record CoverRequest(@NotNull @Positive Long assetId) {}
    public record CoverResponse(Long coverAssetId, String coverUrl, Instant coverUrlExpiresAt) {}
}
