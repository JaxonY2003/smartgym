package com.jaxon.smart_gym.profile.internal.dto.response;

import java.util.List;

public record UserEquipmentResponse(
        boolean configured,
        List<EquipmentItem> items) {

    public record EquipmentItem(
            Long equipmentId,
            String equipmentName,
            Integer quantity,
            String catalogStatus) {
    }
}
