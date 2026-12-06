package com.pandora.coreservice.service;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.config.FaceProperties;
import com.pandora.coreservice.controller.KioskAttendanceController;
import com.pandora.coreservice.controller.KioskController;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.dto.FaceEmbeddingResult;
import com.pandora.coreservice.entity.AssignmentStatus;
import com.pandora.coreservice.entity.AttendanceLog;
import com.pandora.coreservice.entity.Employee;
import com.pandora.coreservice.entity.EmployeeStatus;
import com.pandora.coreservice.entity.KioskDevice;
import com.pandora.coreservice.entity.ShiftAssignment;
import com.pandora.coreservice.exception.GlobalExceptionHandler;
import com.pandora.coreservice.repo.AttendanceLogRepository;
import com.pandora.coreservice.repo.EmployeeFaceSampleRepository;
import com.pandora.coreservice.repo.EmployeeRepository;
import com.pandora.coreservice.repo.KioskDeviceRepository;
import com.pandora.coreservice.repo.ShiftAssignmentRepository;
import com.pandora.coreservice.repo.StoredFaceSample;
import com.pandora.coreservice.security.SecurityRequestLimits;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Real Java feature path; HTTP inference, repository storage and Redis all stay in-process mocks.
class KioskAttendanceContractTest {
    private static final String ATTENDANCE = "/api/kiosk/attendance";
    private static final String UPSTREAM = "http://face-contract.invalid";
    private static final String INTERNAL_KEY = "synthetic-contract-key";
    private static final String MODEL_VERSION = "a".repeat(64);
    private static final String POLICY = "b".repeat(64);
    private static final byte[] FRAME = {1, 2, 3};
    private static final String FRAME_HASH = sha256(FRAME);
    private static final Instant NOW = Instant.parse("2026-11-29T03:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID REQUEST = id(10);
    private static final UUID EMPLOYEE = id(20);

    private final KioskDeviceRepository devices = mock(KioskDeviceRepository.class);
    private final AttendanceLogRepository logs = mock(AttendanceLogRepository.class);
    private final EmployeeFaceSampleRepository samples = mock(EmployeeFaceSampleRepository.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final ShiftAssignmentRepository assignments = mock(ShiftAssignmentRepository.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final ObjectMapper json = new ObjectMapper();
    private final FaceEmbeddingCipher cipher = FaceEmbeddingCipherTest.cipher();
    private final KioskDeviceService deviceService = new KioskDeviceService(devices, CLOCK, mock(SecurityAudit.class));
    private final SecurityRequestLimits limits = new SecurityRequestLimits(redis, new SecretKeySpec(new byte[32], "HmacSHA256"));
    private FaceServiceClient face;
    private KioskRecognitionService recognition;
    private AttendanceScanWriter writer;
    private MockRestServiceServer upstream;
    private MockMvc mvc;
    private KioskDevice device;

    @BeforeEach
    void setUp() {
        var props = new FaceProperties();
        props.getService().setSecret(INTERNAL_KEY);
        props.getService().setExpectedModelVersion(MODEL_VERSION);
        var builder = RestClient.builder().baseUrl(UPSTREAM);
        upstream = MockRestServiceServer.bindTo(builder).build();
        face = new FaceServiceClient(builder.build(), props, new MockEnvironment(), json);
        recognition = new KioskRecognitionService(face, samples, props, cipher);
        writer = new AttendanceScanWriter(deviceService, logs, recognition, employees, assignments,
                new AttendanceDedup(redis), CLOCK);
        mvc = mvc(true, POLICY);
        device = device(1, KioskDevice.Status.ACTIVE);
    }

    @ParameterizedTest
    @CsvSource({"false, pinned", "true, ''", "true, invalid"})
    void disabledOrUnpinnedConfigurationFailsBeforeQuotaAndInference(boolean enabled, String fingerprint) throws Exception {
        mvc = mvc(enabled, "pinned".equals(fingerprint) ? POLICY : fingerprint);
        mvc.perform(get(ATTENDANCE + "/status").header(DeviceDto.KEY_HEADER, key(1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.writeEnabled").value(false));
        error(scan(key(1), REQUEST), 403, 1031);
        verifyNoInteractions(redis, samples, employees, assignments);
        verify(devices, never()).findForUpdateByKeyHash(anyString());
        assertNoInsert();
        upstream.verify();
    }

    @Test
    void activeDeviceIsRequiredBeforeReceiptLookupQuotaAndInference() throws Exception {
        device(2, KioskDevice.Status.REVOKED);
        error(scan(null, REQUEST), 401, 1002);
        error(scan(key(3), REQUEST), 401, 1002);
        error(scan(key(2), REQUEST), 403, 1003);
        error(result(key(2), REQUEST), 403, 1003);
        verifyNoInteractions(logs, redis, samples, employees, assignments);
        upstream.verify();
    }

    @Test
    void redisQuotaOutagePreventsCallingInference() throws Exception {
        when(redis.execute(anyScript(), eq(quotaKey(device)), eq("60000"), eq("10")))
                .thenThrow(new RedisConnectionFailureException("synthetic outage"));
        error(scan(key(1), REQUEST), 503, 1039);
        verify(devices, never()).findForUpdateByKeyHash(anyString());
        verifyNoInteractions(samples, employees, assignments, values);
        assertNoInsert();
        upstream.verify();
    }

    @ParameterizedTest
    @CsvSource({"422, LIVENESS_REJECTED, 422, 1032", "503, ATTENDANCE_INFERENCE_UNAVAILABLE, 503, 1019",
            "504, TIMEOUT, 504, 1020"})
    void rejectedOrUnavailableInferenceNeverReachesMatchingOrPersistence(int upstreamStatus, String detail,
                                                                           int status, int code) throws Exception {
        allowDeviceQuota();
        expectInference(withRawStatus(upstreamStatus).contentType(MediaType.APPLICATION_JSON)
                .body("{\"detail\":\"" + detail + "\"}"));
        error(scan(key(1), REQUEST), status, code);
        verify(devices, never()).findForUpdateByKeyHash(anyString());
        verifyNoInteractions(samples, employees, assignments, values);
        assertNoInsert();
        upstream.verify();
    }

    @ParameterizedTest
    @CsvSource({"frameSha256", "policyFingerprint"})
    void mismatchedInferenceBindingNeverReachesMatchingOrPersistence(String field) throws Exception {
        allowDeviceQuota();
        var response = validInference();
        response.put(field, "c".repeat(64));
        expectInference(withSuccess(json.writeValueAsString(response), MediaType.APPLICATION_JSON));
        error(scan(key(1), REQUEST), 502, 1018);
        verify(devices, never()).findForUpdateByKeyHash(anyString());
        verifyNoInteractions(samples, employees, assignments, values);
        assertNoInsert();
        upstream.verify();
    }

    @Test
    void falseReadOnlyRecognitionAndNoMatchingAttendanceCannotWrite() throws Exception {
        when(redis.execute(anyScript(), anyList(), eq("60000"), eq("10"))).thenReturn(0L);
        upstream.expect(requestTo(UPSTREAM + "/enrollment/embed")).andRespond(validInferenceResponse());
        expectInference(validInferenceResponse());
        when(samples.findActiveCandidateSamples()).thenReturn(List.of(enrolledVector(0f, 1f)));

        mvc.perform(multipart("/api/kiosk/recognize").file(frame()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.success").value(false))
                .andExpect(jsonPath("$.result.reason").value("UNKNOWN"));
        error(scan(key(1), REQUEST), 422, 1033);
        verify(samples, times(2)).findActiveCandidateSamples();
        verifyNoInteractions(employees, assignments, values);
        assertNoInsert();
        upstream.verify();
    }

    @Test
    void redisDedupOutageAfterMatchingReturnsUnavailableWithoutAReceipt() throws Exception {
        allowDeviceQuota();
        expectInference(validInferenceResponse());
        eligibleMatch();
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent("solips:attendance:scan:" + EMPLOYEE, REQUEST.toString(), Duration.ofSeconds(60)))
                .thenThrow(new RedisConnectionFailureException("synthetic outage"));
        error(scan(key(1), REQUEST), 503, 1036);
        error(result(key(1), REQUEST), 404, 1005);
        assertNoInsert();
        upstream.verify();
    }

    @Test
    void acceptedFramePersistsItsBindingAndOnlyTheOwningDeviceCanReadOrReplay() throws Exception {
        allowDeviceQuota();
        expectInference(validInferenceResponse());
        var assignment = eligibleMatch();
        device(2, KioskDevice.Status.ACTIVE);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent("solips:attendance:scan:" + EMPLOYEE, REQUEST.toString(), Duration.ofSeconds(60)))
                .thenReturn(true);

        receipt(scan(key(1), REQUEST), REQUEST, NOW);
        var saved = ArgumentCaptor.forClass(AttendanceLog.class);
        verify(logs).saveAndFlush(saved.capture());
        var row = saved.getValue();
        assertThat(row.getDevice()).isSameAs(device);
        assertThat(row.getAssignment()).isSameAs(assignment);
        assertThat(row.getRequestId()).isEqualTo(REQUEST);
        assertThat(row.getScanTime()).isEqualTo(NOW);
        assertThat(row.getFrameSha256()).isEqualTo(FRAME_HASH);
        assertThat(row.getPolicyFingerprint()).isEqualTo(POLICY);
        when(logs.findReceipt(REQUEST)).thenReturn(Optional.of(receiptSource(row.getDevice(), row.getScanTime())));

        mvc = mvc(false, POLICY);
        receipt(result(key(1), REQUEST), REQUEST, NOW);
        receipt(scan(key(1), REQUEST), REQUEST, NOW);
        error(result(key(2), REQUEST), 404, 1005);
        error(scan(key(2), REQUEST), 400, 1004);
        device.setStatus(KioskDevice.Status.REVOKED);
        error(result(key(1), REQUEST), 403, 1003);
        error(scan(key(1), REQUEST), 403, 1003);
        verify(redis).execute(anyScript(), eq(quotaKey(device)), eq("60000"), eq("10"));
        verify(values).setIfAbsent("solips:attendance:scan:" + EMPLOYEE, REQUEST.toString(), Duration.ofSeconds(60));
        verifyNoMoreInteractions(values);
        verify(logs, times(1)).saveAndFlush(any());
        upstream.verify();
    }

    @Test
    void fiveKiosksConcurrentlyReplayOnlyTheirOwnReceiptsWithMockedStorage() throws Exception {
        var rendezvous = new CyclicBarrier(5);
        for (int i = 1; i <= 5; i++) {
            var kiosk = device(i, KioskDevice.Status.ACTIVE);
            var recordedAt = NOW.minusSeconds(i);
            var receipt = receiptSource(kiosk, recordedAt);
            when(logs.findReceipt(id(100 + i))).thenAnswer(invocation -> {
                rendezvous.await(10, TimeUnit.SECONDS);
                return Optional.of(receipt);
            });
        }

        var workers = Executors.newFixedThreadPool(5);
        try {
            List<Future<?>> checks = new ArrayList<>();
            for (int i = 1; i <= 5; i++) {
                int kiosk = i;
                var request = id(100 + kiosk);
                var foreignRequest = id(100 + kiosk % 5 + 1);
                checks.add(workers.submit(() -> {
                    receipt(scan(key(kiosk), request), request, NOW.minusSeconds(kiosk));
                    error(result(key(kiosk), foreignRequest), 404, 1005);
                    return null;
                }));
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
            for (var check : checks) {
                check.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            }
        } finally {
            workers.shutdownNow();
        }
        verifyNoInteractions(redis, samples, employees, assignments);
        verify(devices, never()).findForUpdateByKeyHash(anyString());
        assertNoInsert();
        upstream.verify();
    }

    private MockMvc mvc(boolean enabled, String policy) {
        var service = new KioskAttendanceService(deviceService, logs, writer, face, CLOCK, limits, enabled, policy);
        return MockMvcBuilders.standaloneSetup(new KioskAttendanceController(service), new KioskController(recognition, limits))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private KioskDevice device(int index, KioskDevice.Status status) {
        var kiosk = new KioskDevice();
        kiosk.setId(id(index));
        kiosk.setDeviceCode("TEST-" + index);
        kiosk.setName("Synthetic kiosk " + index);
        kiosk.setStatus(status);
        var hash = sha256(key(index).getBytes(StandardCharsets.US_ASCII));
        when(devices.findByKeyHash(hash)).thenReturn(Optional.of(kiosk));
        when(devices.findForUpdateByKeyHash(hash)).thenReturn(Optional.of(kiosk));
        return kiosk;
    }

    private static UUID id(int number) {
        return new UUID(0, number);
    }

    private static String key(int index) {
        byte[] bytes = new byte[32];
        bytes[0] = (byte) index;
        return "kiosk_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static MockMultipartFile frame() {
        return new MockMultipartFile("image", "synthetic.jpg", "image/jpeg", FRAME);
    }

    private ResultActions scan(String key, UUID request) throws Exception {
        var builder = multipart(ATTENDANCE + "/scan").file(frame()).param("requestId", request.toString())
                .param("clientCaptureTime", NOW.minusSeconds(300).toString());
        if (key != null) builder.header(DeviceDto.KEY_HEADER, key);
        return mvc.perform(builder);
    }

    private ResultActions result(String key, UUID request) throws Exception {
        return mvc.perform(get(ATTENDANCE + "/result/{requestId}", request).header(DeviceDto.KEY_HEADER, key));
    }

    private static void error(ResultActions response, int httpStatus, int code) throws Exception {
        response.andExpect(status().is(httpStatus)).andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.result").doesNotExist());
    }

    private static void receipt(ResultActions response, UUID request, Instant at) throws Exception {
        response.andExpect(status().isOk()).andExpect(jsonPath("$.result.length()").value(4))
                .andExpect(jsonPath("$.result.accepted").value(true)).andExpect(jsonPath("$.result.reason").value("SUCCESS"))
                .andExpect(jsonPath("$.result.requestId").value(request.toString()))
                .andExpect(jsonPath("$.result.recordedAt").value(at.toString()));
    }

    private static AttendanceLogRepository.ReceiptSource receiptSource(KioskDevice kiosk, Instant scanTime) {
        return new AttendanceLogRepository.ReceiptSource() {
            @Override public UUID getDeviceId() { return kiosk.getId(); }
            @Override public Instant getScanTime() { return scanTime; }
        };
    }

    private void expectInference(ResponseCreator response) {
        upstream.expect(requestTo(UPSTREAM + "/attendance/infer"))
                .andExpect(method(HttpMethod.POST)).andExpect(header(FaceServiceClient.INTERNAL_SERVICE_HEADER, INTERNAL_KEY))
                .andExpect(content().multipartDataContains(Map.of("file", FRAME))).andRespond(response);
    }

    private ResponseCreator validInferenceResponse() {
        return withSuccess(json.writeValueAsString(validInference()), MediaType.APPLICATION_JSON);
    }

    private tools.jackson.databind.node.ObjectNode validInference() {
        var response = json.createObjectNode();
        response.put("dimension", 512).put("modelId", "buffalo_l").put("modelVersion", MODEL_VERSION)
                .put("preprocessingVersion", "enrollment-v1").put("livenessScore", .91)
                .put("frameSha256", FRAME_HASH).put("policyFingerprint", POLICY);
        vector(1f, 0f).forEach(response.putArray("embedding")::add);
        return response;
    }

    private ShiftAssignment eligibleMatch() {
        when(samples.findActiveCandidateSamples()).thenReturn(List.of(enrolledVector(1f, 0f)));
        var employee = new Employee();
        employee.setId(EMPLOYEE);
        employee.setStatus(EmployeeStatus.ACTIVE);
        when(employees.findActiveByIdForUpdate(EMPLOYEE)).thenReturn(Optional.of(employee));
        var assignment = new ShiftAssignment();
        when(assignments.findOpenForUpdate(EMPLOYEE, AssignmentStatus.ASSIGNED, NOW)).thenReturn(List.of(assignment));
        return assignment;
    }

    private StoredFaceSample enrolledVector(float x, float y) {
        var sample = new StoredFaceSample(id(30), id(31), EMPLOYEE, 0, null, 512,
                "buffalo_l", MODEL_VERSION, "enrollment-v1");
        return FaceEmbeddingCipherTest.withBlob(sample,
                cipher.seal(sample, FaceEmbeddingResult.floatsToBytes(vector(x, y))));
    }

    private static List<Float> vector(float x, float y) {
        var values = new ArrayList<>(Collections.nCopies(512, 0f));
        values.set(0, x);
        values.set(1, y);
        return values;
    }

    private void allowDeviceQuota() {
        when(redis.execute(anyScript(), eq(quotaKey(device)), eq("60000"), eq("10"))).thenReturn(0L);
    }

    private static List<String> quotaKey(KioskDevice device) {
        return List.of("solips:security:v1:face:device:" + device.getId());
    }

    private static RedisScript<Long> anyScript() {
        return org.mockito.ArgumentMatchers.<RedisScript<Long>>any();
    }

    private void assertNoInsert() {
        verify(logs, never()).saveAndFlush(any());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
