package com.patientmanagement.authservice.dto;

import com.patientmanagement.authservice.entity.Role;

import java.time.Instant;

public record UserResponse(
        String id,
        String username,
        Role role,
        boolean enabled,
        Instant createdAt
) {
}
