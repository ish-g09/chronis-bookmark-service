package com.chronis.bookmark.api.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class AccountDtos {

    private AccountDtos() {
    }

    public record RegisterUserRequest(
            @NotBlank @Email String email,
            @NotBlank @Size(max = 120) String displayName) {
    }

    public record RegisterUserResponse(
            UUID userId,
            String email,
            String displayName,
            String apiToken,
            Instant createdAt) {
    }

    public record RegisterDeviceRequest(
            @NotBlank @Size(max = 100) String hardwareSerial,
            @NotBlank @Size(max = 50) String firmwareVersion) {
    }

    public record RegisterDeviceResponse(
            UUID deviceId,
            UUID ownerId,
            String hardwareSerial,
            String firmwareVersion,
            String status,
            String deviceToken,
            Instant createdAt) {
    }

    public record DeviceSummaryResponse(
            UUID deviceId,
            String hardwareSerial,
            String firmwareVersion,
            String status,
            Instant revokedAt,
            Instant createdAt) {
    }
}
