package com.pandora.coreservice.controller;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.FaceDeleteRequest;
import com.pandora.coreservice.dto.FaceEnrollmentResponse;
import com.pandora.coreservice.dto.FaceQualityCheckResponse;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.security.AccountSession;
import com.pandora.coreservice.security.SecurityRequestLimits;
import com.pandora.coreservice.service.FaceEnrollmentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.WebUtils;

import java.util.Iterator;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/employees/{id}/face")
@RequiredArgsConstructor
@Validated
public class FaceEnrollmentController {

    private final FaceEnrollmentService faceEnrollmentService;
    private final SecurityRequestLimits limits;

    @GetMapping
    public ResponseEntity<ApiResponse<FaceEnrollmentResponse>> getStatus(
            @PathVariable("id") UUID id) {
        FaceEnrollmentResponse response = faceEnrollmentService.getStatus(id);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(response));
    }

    @PutMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<FaceEnrollmentResponse>> enroll(
            @PathVariable("id") UUID id,
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam("images") List<MultipartFile> images,
            @RequestParam(name = "expectedRevision", required = true) @NotNull @PositiveOrZero Long expectedRevision,
            HttpServletRequest request) {

        MultipartHttpServletRequest multipartRequest = WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
        if (multipartRequest == null && request instanceof MultipartHttpServletRequest mr) {
            multipartRequest = mr;
        }
        if (multipartRequest != null) {
            for (Iterator<String> it = multipartRequest.getFileNames(); it.hasNext(); ) {
                String fieldName = it.next();
                if (!"images".equals(fieldName)) {
                    throw new AppException(ErrorCode.INVALID_REQUEST);
                }
            }
        }

        UUID adminId = AccountSession.from(jwt).userId();
        var response = SecurityAudit.face(SecurityAudit.Action.FACE_ENROLL, adminId, id, () -> {
            limits.faceActor(adminId);
            return faceEnrollmentService.enroll(id, adminId, images, expectedRevision);
        });
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(response));
    }

    @DeleteMapping
    public ResponseEntity<ApiResponse<FaceEnrollmentResponse>> delete(
            @PathVariable("id") UUID id,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody(required = true) FaceDeleteRequest request) {
        var response = SecurityAudit.face(SecurityAudit.Action.FACE_DELETE, AccountSession.from(jwt).userId(), id,
                () -> faceEnrollmentService.delete(id, request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(response));
    }

    @PostMapping(path = "/quality", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<FaceQualityCheckResponse>> checkQuality(
            @PathVariable("id") UUID id,
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam("image") MultipartFile image,
            HttpServletRequest request) {

        MultipartHttpServletRequest multipartRequest = WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
        if (multipartRequest == null && request instanceof MultipartHttpServletRequest mr) {
            multipartRequest = mr;
        }
        if (multipartRequest != null) {
            for (Iterator<String> it = multipartRequest.getFileNames(); it.hasNext(); ) {
                String fieldName = it.next();
                if (!"image".equals(fieldName)) {
                    throw new AppException(ErrorCode.INVALID_REQUEST);
                }
            }
        }

        UUID adminId = AccountSession.from(jwt).userId();
        var response = SecurityAudit.face(SecurityAudit.Action.FACE_QUALITY, adminId, id, () -> {
            limits.faceActor(adminId);
            return faceEnrollmentService.checkQuality(id, image);
        });
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(response));
    }
}
