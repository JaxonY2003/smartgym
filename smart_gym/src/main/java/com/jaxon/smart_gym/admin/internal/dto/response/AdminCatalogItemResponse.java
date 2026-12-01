package com.jaxon.smart_gym.admin.internal.dto.response;

import java.time.Instant;

public record AdminCatalogItemResponse(long id, String name, String detail, String status,
        Long coverAssetId, String coverUrl, Instant coverUrlExpiresAt, Boolean agentPlanEligible) {
    public AdminCatalogItemResponse(long id, String name, String detail, String status,
            Long coverAssetId, String coverUrl, Instant coverUrlExpiresAt) {
        this(id, name, detail, status, coverAssetId, coverUrl, coverUrlExpiresAt, null);
    }
    public AdminCatalogItemResponse(long id, String name, String detail, String status) {
        this(id, name, detail, status, null, null, null);
    }
}
