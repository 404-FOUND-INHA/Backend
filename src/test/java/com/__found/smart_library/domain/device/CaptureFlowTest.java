package com.__found.smart_library.domain.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.__found.smart_library.domain.observation.controller.VisionReceiveTestSupport;
import com.__found.smart_library.domain.shelf.service.FloorLayoutService;
import com.__found.smart_library.domain.scan.service.ScanSessionService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.core.io.ClassPathResource;
import java.nio.charset.StandardCharsets;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

import software.amazon.awssdk.services.ecs.EcsClient;

import java.util.Map;
import java.util.UUID;

@SpringBootTest(
        properties = {
            "device.capture.enabled=true",
            "device.capture.interval-ms=3600000",
            "device.capture.key=" + CaptureFlowTest.KEY,
            "app.vision.api-key=test-only-vision-api-key-not-a-secret-000001"
        })
class CaptureFlowTest extends VisionReceiveTestSupport {
    static final String KEY = "local-dummy-device-key-00000000000000";
    private static final String DEVICE_SHELF = "DEVICE-" + UUID.randomUUID();

    @DynamicPropertySource
    static void configureShelf(DynamicPropertyRegistry registry) {
        registry.add("device.capture.shelf-code", () -> DEVICE_SHELF);
    }

    @MockitoBean EcsClient ecs;
    @MockitoBean CaptureRuntime.Fleet fleet;
    @Autowired CaptureJobs jobs;
    @Autowired FloorLayoutService floors;
    @Autowired ScanSessionService sessions;

    @AfterEach
    void removeJobs() {
        jdbc.update("delete from device_capture_job where shelf_code=?", DEVICE_SHELF);
        // The shared fixture removes shelves by their per-test prefix.
        jdbc.update("update shelf set shelf_code=? where shelf_code=?", prefix + "A", DEVICE_SHELF);
    }

    @Test
    void savesOnlyTheChosenShelfAndScalesDownAfterCommit() throws Exception {
        insertShelf(DEVICE_SHELF, prefix);
        long session = start(prefix);
        assertThat(jobs.phase(session)).isEqualTo("QUEUED");
        assertThat(
                        count(
                                "select count(*) from scan_session_shelf where scan_session_id=?",
                                session))
                .isOne();
        UUID device = UUID.randomUUID();

        assertThat(status(claim(device, "incorrect"))).isEqualTo(401);
        when(fleet.target(1)).thenReturn(true);
        jobs.reconcile();
        assertThat(status(claim(device, KEY))).isEqualTo(204);

        when(fleet.ready()).thenReturn(true);
        jobs.reconcile();
        var command = json(claim(device, KEY));
        String token = command.path("uploadToken").asText();
        assertThat(command.path("sessionId").asLong()).isEqualTo(session);
        assertThat(json(claim(device, KEY)).path("shelfCode").asText()).isEqualTo(DEVICE_SHELF);
        assertThat(status(claim(UUID.randomUUID(), KEY))).isEqualTo(204);
        jobs.reconcile();
        verify(fleet, never()).target(0);

        var result =
                body(
                        session,
                        shelf(DEVICE_SHELF, Map.of("detectedOrder", 1, "ocrText", "자료구조 005.1")));
        assertThat(status(send(result))).isEqualTo(409);
        assertThat(status(sendCapture(result, token))).isEqualTo(201);
        assertThat(observationCount(session)).isOne();
        assertThat(sessionStatus(session)).isEqualTo("REVIEW");
        assertThat(status(claim(device, KEY))).isEqualTo(204);
        assertThat(status(sendCapture(result, token))).isEqualTo(200);
        assertThat(observationCount(session)).isOne();
        when(fleet.target(0)).thenReturn(false, true);
        jobs.reconcile();
        jobs.reconcile();
        assertThat(jobs.phase(session)).isEqualTo("SAVED");
        verify(fleet, times(2)).target(0);
    }

    @Test
    void receivingTheConfiguredShelfStartsReviewAndMakesItsResultVisibleInTheMap() throws Exception {
        var selected = insertShelf(DEVICE_SHELF, prefix);
        var untouched = insertShelf(prefix + "B", prefix);
        var room = sessions.getRooms().stream().filter(r -> prefix.equals(r.zone())).findFirst().orElseThrow();
        assertThat(room.captureShelfCode()).isEqualTo(DEVICE_SHELF);
        assertThat(room.shelfCount()).isOne();
        long session = start(prefix);
        assertThat(count("select count(*) from scan_session_shelf where scan_session_id=?", session)).isOne();
        when(fleet.target(1)).thenReturn(true);
        when(fleet.ready()).thenReturn(true);
        jobs.reconcile();
        UUID device = UUID.randomUUID();
        var command = json(claim(device, KEY));
        assertThat(command.path("shelfCode").asText()).isEqualTo(DEVICE_SHELF);
        String token = command.path("uploadToken").asText();
        assertThat(status(sendCapture(body(session, shelf(prefix + "B")), token))).isEqualTo(409);
        assertThat(status(sendCapture(body(session, shelf(DEVICE_SHELF), shelf(prefix + "B")), token))).isEqualTo(409);

        var body = body(session, shelf(DEVICE_SHELF, Map.of("detectedOrder", 1, "ocrText", "자료구조")));
        assertThat(status(sendCapture(body, token))).isEqualTo(201);
        assertThat(status(claim(device, KEY))).isEqualTo(204);
        when(fleet.target(0)).thenReturn(true);
        jobs.reconcile();
        assertThat(jobs.phase(session)).isEqualTo("SAVED");
        assertThat(status(sendCapture(body, token))).isEqualTo(200);
        assertThat(status(sendCapture(body(session, shelf(DEVICE_SHELF)), token))).isEqualTo(409);
        assertThat(observationCount(session)).isOne();
        assertThat(sessionStatus(session)).isEqualTo("REVIEW");
        var mappedRoom = floors.rooms().stream().filter(r -> prefix.equals(r.zone())).findFirst().orElseThrow();
        assertThat(mappedRoom.latestSessionId()).isEqualTo(session);
        assertThat(mappedRoom.shelfSessions()).containsEntry(selected, session).doesNotContainKey(untouched);
        assertThat(count("select count(*) from scan_session_shelf where scan_session_id=? and shelf_id=? " +
                "and scan_status='RESULT_RECEIVED' and detected_book_count=1", session, selected)).isOne();
        assertThat(count("select count(*) from scan_session_shelf where scan_session_id=? and shelf_id=?", session, untouched)).isZero();
    }

    @Test
    void migratesAnAlreadyReceivedDeviceShelfWithoutAnotherPhoto() throws Exception {
        long captured = insertShelf(DEVICE_SHELF, prefix);
        long other = insertShelf(prefix + "B", prefix);
        long session = start(prefix);
        jdbc.update("insert into scan_session_shelf(scan_session_id, shelf_id, scan_status) values (?, ?, 'WAITING')",
                session, other);
        jdbc.update("update scan_session_shelf set scan_status='RESULT_RECEIVED', detected_book_count=0 "
                + "where scan_session_id=? and shelf_id=?", session, captured);
        var ordinary = fixture(2);

        var migration = new ClassPathResource("db/migration/V17__scope_device_scan_to_capture_shelf.sql");
        jdbc.execute(migration.getContentAsString(StandardCharsets.UTF_8));

        assertThat(sessionStatus(session)).isEqualTo("REVIEW");
        assertThat(count("select count(*) from scan_session_shelf where scan_session_id=? and shelf_id=?",
                session, other)).isZero();
        assertThat(count("select count(*) from scan_session_shelf where scan_session_id=? and shelf_id=? "
                + "and detected_book_count=0", session, captured)).isOne();
        assertThat(sessionStatus(ordinary.sessionId())).isEqualTo("IN_PROGRESS");
        assertThat(count("select count(*) from scan_session_shelf where scan_session_id=?", ordinary.sessionId())).isEqualTo(2);
    }

    @Test
    void creatingAnotherRoomDoesNotDispatchTheDevice() throws Exception {
        insertShelf(prefix + "B", prefix);
        long session = start(prefix);
        jobs.reconcile();
        assertThat(count("select count(*) from device_capture_job where session_id=?", session)).isZero();
        verifyNoInteractions(fleet);
    }

    @Test
    void releasesCapacityAndRejectsLateResultsWhenTheCaptureExpires() throws Exception {
        insertShelf(DEVICE_SHELF, prefix);
        long session = start(prefix);
        when(fleet.target(1)).thenReturn(true);
        when(fleet.ready()).thenReturn(true);
        jobs.reconcile();
        String token = json(claim(UUID.randomUUID(), KEY)).path("uploadToken").asText();
        jdbc.update("update device_capture_job set expires_at=now() where session_id=?", session);
        assertThat(status(sendCapture(body(session, shelf(DEVICE_SHELF)), token))).isEqualTo(409);
        when(fleet.target(0)).thenReturn(true);
        jobs.reconcile();
        assertThat(jobs.phase(session)).isEqualTo("EXPIRED");
        assertThat(status(claim(UUID.randomUUID(), KEY))).isEqualTo(204);
        assertThat(sessionStatus(session)).isEqualTo("IN_PROGRESS");
        assertThat(observationCount(session)).isZero();
    }

    @Test
    void stopsAnOrphanedTaskAfterSessionDeletion() throws Exception {
        insertShelf(DEVICE_SHELF, prefix);
        long session = start(prefix);
        jdbc.update("delete from scan_session_shelf where scan_session_id=?", session);
        jdbc.update("delete from scan_session where scan_session_id=?", session);
        when(fleet.target(0)).thenReturn(true);
        jobs.reconcile();
        assertThat(jobs.phase(session)).isEqualTo("CANCELLED");
        verify(fleet).target(0);
    }

    private MvcResult sendCapture(Object body, String token) throws Exception {
        return mockMvc.perform(
                        post("/api/vision/observations")
                                .header(
                                        "X-Vision-Api-Key",
                                        "test-only-vision-api-key-not-a-secret-000001")
                                .header("X-Capture-Token", token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsBytes(body)))
                .andReturn();
    }

    private long start(String zone) throws Exception {
        var result = mockMvc.perform(post("/api/scan-sessions")
                        .with(jwt().jwt(j -> j.subject(userId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_LIBRARIAN")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of("zone", zone, "sessionName", "장비 점검"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated())
                .andReturn();
        return json(result).path("data").path("id").asLong();
    }

    private MvcResult claim(UUID device, String key) throws Exception {
        return mockMvc.perform(
                        post("/api/device-capture/claim")
                                .header("X-Device-Id", device)
                                .header("X-Device-Key", key))
                .andReturn();
    }
}
