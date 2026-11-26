package com.jaxon.smart_gym.admin.internal.dto.response;

import java.time.OffsetDateTime;
import java.util.List;

public record AdminUserResponse(long id, String account, String displayName, String status, List<String> roles,
        OffsetDateTime lastLoginAt, OffsetDateTime createdAt) {
}
