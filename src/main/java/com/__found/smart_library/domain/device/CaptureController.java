package com.__found.smart_library.domain.device;

import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import com.__found.smart_library.global.response.ApiResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "device.capture.enabled", havingValue = "true")
@RequestMapping("/api/device-capture")
class CaptureController {
    private final CaptureJobs jobs;
    private final byte[] deviceKey;

    CaptureController(CaptureJobs jobs, @Value("${device.capture.key:}") String key) {
        if (key.isBlank() || key.length() < 32)
            throw new IllegalArgumentException("DEVICE_CAPTURE_KEY must have >=32 characters");
        this.jobs = jobs;
        this.deviceKey = key.getBytes(StandardCharsets.UTF_8);
    }

    @GetMapping("/jobs/{id}")
    @PreAuthorize("hasRole('LIBRARIAN')")
    public ApiResponse<String> phase(@PathVariable long id) {
        return ApiResponse.ok(jobs.phase(id));
    }

    @PostMapping("/claim")
    public ResponseEntity<CaptureJobs.Job> claim(
            @RequestHeader(value = "X-Device-Key", defaultValue = "") String key,
            @RequestHeader("X-Device-Id") UUID device) {
        if (!MessageDigest.isEqual(deviceKey, key.getBytes(StandardCharsets.UTF_8)))
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        var job = jobs.claim(device);
        return job == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(job);
    }
}
