package com.jaxon.smart_gym.training.internal.dto.response;

import java.time.Instant;

public record EquipmentResponse(
        Long id,
        String name,
        String category,
        String status,
        String brand,
        String description,
        Long coverAssetId,
        String coverUrl,
        Instant coverUrlExpiresAt
) {
}
