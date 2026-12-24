package com.chronis.bookmark.security;

import com.chronis.bookmark.domain.DeviceEntity;
import com.chronis.bookmark.domain.UserEntity;
import com.chronis.bookmark.exception.ApiException;
import com.chronis.bookmark.repository.DeviceRepository;
import com.chronis.bookmark.repository.UserRepository;
import com.chronis.bookmark.service.AuditService;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final DeviceRepository deviceRepository;
    private final AuditService auditService;

    public AuthService(
            UserRepository userRepository,
            DeviceRepository deviceRepository,
            AuditService auditService) {
        this.userRepository = userRepository;
        this.deviceRepository = deviceRepository;
        this.auditService = auditService;
    }

    public UserEntity authenticateUser(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    "USER_UNAUTHORIZED",
                    "Missing or malformed Authorization Bearer token");
        }
        String rawToken = authorizationHeader.substring("Bearer ".length()).trim();
        if (rawToken.isEmpty()) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    "USER_UNAUTHORIZED",
                    "Bearer token must not be blank");
        }
        String hash = TokenHasher.sha256Hex(rawToken);
        return userRepository.findByApiTokenHash(hash)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.UNAUTHORIZED,
                        "USER_UNAUTHORIZED",
                        "Invalid user authentication token"));
    }

    public DeviceEntity authenticateDevice(String deviceIdHeader, String deviceTokenHeader, String traceId) {
        if (deviceIdHeader == null || deviceIdHeader.isBlank()
                || deviceTokenHeader == null || deviceTokenHeader.isBlank()) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    "DEVICE_UNAUTHORIZED",
                    "Headers X-Device-Id and X-Device-Token are required");
        }

        UUID deviceId;
        try {
            deviceId = UUID.fromString(deviceIdHeader.trim());
        } catch (IllegalArgumentException e) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_DEVICE_ID",
                    "X-Device-Id must be a valid UUID");
        }

        DeviceEntity device = deviceRepository.findById(deviceId)
                .orElseThrow(() -> {
                    auditService.record(traceId, deviceId, null, null, "DEVICE_AUTH", "REJECTED", "Unknown device");
                    return new ApiException(
                            HttpStatus.UNAUTHORIZED,
                            "DEVICE_UNAUTHORIZED",
                            "Unknown pendant device or invalid credentials");
                });

        if (!TokenHasher.matchesHash(deviceTokenHeader.trim(), device.getTokenHash())) {
            auditService.record(
                    traceId, device.getId(), device.getOwnerId(), null, "DEVICE_AUTH", "REJECTED", "Token mismatch");
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    "DEVICE_UNAUTHORIZED",
                    "Unknown pendant device or invalid credentials");
        }

        if (device.isRevoked()) {
            auditService.record(
                    traceId, device.getId(), device.getOwnerId(), null, "DEVICE_AUTH", "REVOKED", "Device is revoked");
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "DEVICE_REVOKED",
                    "This pendant device has been revoked by its owner",
                    Map.of("deviceId", device.getId().toString()));
        }

        return device;
    }
}
