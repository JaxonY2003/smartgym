package com.jaxon.smart_gym.admin.internal.dto.request;

import java.util.Set;

import com.jaxon.smart_gym.admin.internal.domain.AdminRole;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record RolesRequest(@NotEmpty @Size(max = 3) Set<@NotNull AdminRole> roles) {
}
