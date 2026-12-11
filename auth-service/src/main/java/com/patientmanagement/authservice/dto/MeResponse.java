package com.patientmanagement.authservice.dto;

public record MeResponse(
        String id,
        String username,
        String role
) {
}
