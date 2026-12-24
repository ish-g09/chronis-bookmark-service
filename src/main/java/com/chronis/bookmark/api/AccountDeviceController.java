package com.chronis.bookmark.api;

import com.chronis.bookmark.api.dto.AccountDtos.DeviceSummaryResponse;
import com.chronis.bookmark.api.dto.AccountDtos.RegisterDeviceRequest;
import com.chronis.bookmark.api.dto.AccountDtos.RegisterDeviceResponse;
import com.chronis.bookmark.api.dto.AccountDtos.RegisterUserRequest;
import com.chronis.bookmark.api.dto.AccountDtos.RegisterUserResponse;
import com.chronis.bookmark.domain.UserEntity;
import com.chronis.bookmark.security.AuthService;
import com.chronis.bookmark.service.AccountAndDeviceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class AccountDeviceController {

    private final AccountAndDeviceService accountService;
    private final AuthService authService;

    public AccountDeviceController(AccountAndDeviceService accountService, AuthService authService) {
        this.accountService = accountService;
        this.authService = authService;
    }

    @PostMapping("/users")
    public ResponseEntity<RegisterUserResponse> registerUser(
            @Valid @RequestBody RegisterUserRequest payload) {
        return ResponseEntity.status(HttpStatus.CREATED).body(accountService.registerUser(payload));
    }

    @PostMapping("/devices")
    public ResponseEntity<RegisterDeviceResponse> registerDevice(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader,
            @Valid @RequestBody RegisterDeviceRequest payload,
            HttpServletRequest servletReq) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        RegisterDeviceResponse paired = accountService.registerDevice(
                owner, payload, TraceIdFilter.resolve(servletReq));
        return ResponseEntity.status(HttpStatus.CREATED).body(paired);
    }

    @GetMapping("/devices")
    public List<DeviceSummaryResponse> listDevices(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        return accountService.listDevices(owner);
    }

    @PostMapping("/devices/{deviceId}/revoke")
    public DeviceSummaryResponse revokeDevice(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader,
            @PathVariable UUID deviceId,
            HttpServletRequest servletReq) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        return accountService.revokeDevice(owner, deviceId, TraceIdFilter.resolve(servletReq));
    }
}
