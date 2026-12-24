package com.chronis.bookmark.service;

import com.chronis.bookmark.api.dto.AccountDtos.DeviceSummaryResponse;
import com.chronis.bookmark.api.dto.AccountDtos.RegisterDeviceRequest;
import com.chronis.bookmark.api.dto.AccountDtos.RegisterDeviceResponse;
import com.chronis.bookmark.api.dto.AccountDtos.RegisterUserRequest;
import com.chronis.bookmark.api.dto.AccountDtos.RegisterUserResponse;
import com.chronis.bookmark.domain.DeviceEntity;
import com.chronis.bookmark.domain.UserEntity;
import com.chronis.bookmark.exception.ApiException;
import com.chronis.bookmark.repository.DeviceRepository;
import com.chronis.bookmark.repository.UserRepository;
import com.chronis.bookmark.security.TokenHasher;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountAndDeviceService {

    private final UserRepository userRepository;
    private final DeviceRepository deviceRepository;
    private final AuditService auditService;
    private final Clock clock;

    public AccountAndDeviceService(
            UserRepository userRepository,
            DeviceRepository deviceRepository,
            AuditService auditService,
            Clock clock) {
        this.userRepository = userRepository;
        this.deviceRepository = deviceRepository;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public RegisterUserResponse registerUser(RegisterUserRequest request) {
        String normalizedEmail = request.email().trim().toLowerCase();
        if (userRepository.findByEmail(normalizedEmail).isPresent()) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "USER_ALREADY_EXISTS",
                    "An account with that email already exists");
        }

        String rawToken = TokenHasher.generateOpaqueToken("usr");
        Instant now = clock.instant();
        UserEntity user = new UserEntity(
                UUID.randomUUID(),
                normalizedEmail,
                request.displayName().trim(),
                TokenHasher.sha256Hex(rawToken),
                now);
        userRepository.saveAndFlush(user);

        return new RegisterUserResponse(
                user.getId(),
                user.getEmail(),
                user.getDisplayName(),
                rawToken,
                user.getCreatedAt());
    }

    @Transactional
    public RegisterDeviceResponse registerDevice(UserEntity owner, RegisterDeviceRequest request, String traceId) {
        String rawDeviceToken = TokenHasher.generateOpaqueToken("dev");
        Instant now = clock.instant();
        DeviceEntity device = new DeviceEntity(
                UUID.randomUUID(),
                owner.getId(),
                request.hardwareSerial().trim(),
                request.firmwareVersion().trim(),
                TokenHasher.sha256Hex(rawDeviceToken),
                now);
        try {
            deviceRepository.saveAndFlush(device);
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "DEVICE_SERIAL_EXISTS",
                    "A pendant with that hardwareSerial is already registered");
        }

        auditService.record(
                traceId, device.getId(), owner.getId(), null, "DEVICE_REGISTERED", "SUCCESS", device.getHardwareSerial());

        return new RegisterDeviceResponse(
                device.getId(),
                device.getOwnerId(),
                device.getHardwareSerial(),
                device.getFirmwareVersion(),
                device.getStatus().name(),
                rawDeviceToken,
                device.getCreatedAt());
    }

    @Transactional
    public DeviceSummaryResponse revokeDevice(UserEntity owner, UUID deviceId, String traceId) {
        DeviceEntity device = deviceRepository.findById(deviceId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "DEVICE_NOT_FOUND",
                        "Device not found"));

        if (!device.getOwnerId().equals(owner.getId())) {
            auditService.record(
                    traceId, deviceId, owner.getId(), null, "DEVICE_REVOKE", "FORBIDDEN", "Non-owner attempted revoke");
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "DEVICE_ACCESS_DENIED",
                    "You do not have permission to manage this device");
        }

        if (!device.isRevoked()) {
            device.revoke(clock.instant());
            deviceRepository.save(device);
            auditService.record(
                    traceId, device.getId(), owner.getId(), null, "DEVICE_REVOKED", "SUCCESS", "Revoked by owner");
        }

        return toSummary(device);
    }

    @Transactional(readOnly = true)
    public List<DeviceSummaryResponse> listDevices(UserEntity owner) {
        return deviceRepository.findAllByOwnerIdOrderByCreatedAtDesc(owner.getId())
                .stream()
                .map(this::toSummary)
                .toList();
    }

    private DeviceSummaryResponse toSummary(DeviceEntity device) {
        return new DeviceSummaryResponse(
                device.getId(),
                device.getHardwareSerial(),
                device.getFirmwareVersion(),
                device.getStatus().name(),
                device.getRevokedAt(),
                device.getCreatedAt());
    }
}
