package com.__found.smart_library.domain.observation.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.__found.smart_library.domain.scan.service.ScanSessionDeleteService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

class VisionCaptureTest extends ObservationQueryTestSupport {
    @TempDir static Path root;
    @Autowired ScanSessionDeleteService delete;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("app.vision.capture-dir", () -> root.toString());
    }

    @AfterEach
    void cleanupCapture() {
        jdbc.update("delete from device_capture_job where shelf_code like ?", prefix + "%");
        jdbc.update("delete from audit_log where actor_id=?", userId);
    }

    private byte[] jpeg(int width) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, 100, BufferedImage.TYPE_INT_RGB), "jpeg", out);
        return out.toByteArray();
    }

    private MockMultipartHttpServletRequestBuilder photo(Object result, byte[] bytes) throws Exception {
        return multipart(URL)
                .file(new MockMultipartFile("result", "result.json", "application/json",
                        objectMapper.writeValueAsBytes(result)))
                .file(new MockMultipartFile("image", "shelf.jpg", "image/jpeg", bytes));
    }

    private int sendPhoto(Object result, byte[] bytes) throws Exception {
        return status(mockMvc.perform(photo(result, bytes).header(HEADER, API_KEY)).andReturn());
    }

    private Map<String, Object> item(int order, Object box) {
        return Map.of("detectedOrder", order, "ocrText", "", "bbox", box);
    }

    @Test
    void readsOnlyTheAuthenticatedShelfPhotoAndObservationGeometry() throws Exception {
        var fx = fixture(1);
        long id = fx.sessionId();
        long shelf = fx.shelfIds().get(0);
        String url = "/api/scan-sessions/" + id + "/shelves/" + shelf + "/capture";
        assertThat(status(fetch(url))).isEqualTo(204);
        var bytes = jpeg(160);
        var points = List.of(List.of(30, 5), List.of(60, 95), List.of(30, 95));
        var left = new java.util.HashMap<>(item(1, List.of(5, 0, 70, 100)));
        left.put("polygon", points);
        var right = item(2, List.of(90, 5, 160, 90));
        assertThat(sendPhoto(body(id, shelf(fx.shelfCodes().get(0), right, left)), bytes)).isEqualTo(201);
        assertThat(status(mockMvc.perform(get(url)).andReturn())).isEqualTo(401);
        assertThat(status(mockMvc.perform(get(url + "/image")).andReturn())).isEqualTo(401);
        var capture = data(fetch(url));
        assertThat(capture.path("width").asInt()).isEqualTo(160);
        assertThat(capture.path("height").asInt()).isEqualTo(100);
        var observations = data(fetch(shelfUrl(id, shelf)));
        assertThat(capture.at("/spines/0/observationId").asLong()).isPositive()
                .isEqualTo(observations.at("/observations/0/observationId").asLong());
        assertThat(capture.at("/spines/0/polygon")).isEqualTo(objectMapper.valueToTree(points));
        assertThat(capture.at("/spines/1/bbox/left").asInt()).isEqualTo(90);
        assertThat(capture.at("/spines/1/polygon").isMissingNode()).isTrue();
        assertThat(capture.toString()).doesNotContain("spineText", "status", "bookId", "path", "Path");
        var image = fetch(url + "/image").getResponse();
        assertThat(image.getContentType()).isEqualTo("image/jpeg");
        assertThat(image.getContentAsByteArray()).isEqualTo(bytes);
        assertThat(image.getHeader("Cache-Control")).contains("no-store");
        String other = "/api/scan-sessions/" + id + "/shelves/" + (shelf + 1) + "/capture";
        assertThat(status(fetch(other))).isEqualTo(204);
        assertThat(status(fetch(other + "/image"))).isEqualTo(404);
        Files.delete(root.resolve(id + "/original.jpg"));
        assertThat(status(fetch(url + "/image"))).isEqualTo(404);
    }

    @Test
    void associatesBoxesByOrderAndRejectsChangedReplays() throws Exception {
        var fx = fixture(1);
        long id = fx.sessionId();
        String code = fx.shelfCodes().get(0);
        byte[] jpeg = jpeg(160);
        var left = item(1, List.of(10, 0, 70, 100));
        var right = item(2, List.of(90, 5, 160, 90));
        var request = body(id, shelf(code, right, left));
        assertThat(sendPhoto(request, jpeg)).isEqualTo(201);
        assertThat(sessionStatus(id)).isEqualTo("REVIEW");
        var dir = root.resolve(Long.toString(id));
        assertThat(Files.readAllBytes(dir.resolve("original.jpg"))).isEqualTo(jpeg);
        var drawn = ImageIO.read(dir.resolve("annotated.jpg").toFile());
        assertThat(drawn.getWidth()).isEqualTo(160);
        assertThat(drawn.getRGB(10, 40)).isNotEqualTo(drawn.getRGB(40, 40));
        var regions = objectMapper.readTree(jdbc.queryForObject(
                "select spines::text from vision_capture where scan_session_id=?", String.class, id));
        assertThat(regions.at("/0/bbox/left").asInt()).isEqualTo(10);
        assertThat(regions.at("/1/detectedOrder").asInt()).isEqualTo(2);
        assertThat(regions.at("/1/status").asString()).isEqualTo("REVIEW_REQUIRED");
        assertThat(sendPhoto(body(id, shelf(code, left, right)), jpeg)).isEqualTo(200);
        assertThat(sendPhoto(request, jpeg(161))).isEqualTo(409);
        assertThat(sendPhoto(body(id, shelf(code, item(1, List.of(11, 0, 70, 100)), right)), jpeg)).isEqualTo(409);
        assertThat(observationCount(id)).isEqualTo(2);
        delete.delete(id, userId);
        assertThat(count("select count(*) from vision_capture where scan_session_id=?", id)).isZero();
        assertThat(dir).doesNotExist();
    }

    @Test
    void rendersAndReplaysTheOriginalOutlineByOrderAlongsideABox() throws Exception {
        var fx = fixture(1);
        long id = fx.sessionId();
        String code = fx.shelfCodes().get(0);
        var bytes = jpeg(160);
        var points = List.of(List.of(30, 5), List.of(60, 95), List.of(30, 95));
        var left = new java.util.HashMap<>(item(1, List.of(5, 0, 70, 100)));
        left.put("polygon", points);
        var right = item(2, List.of(90, 5, 160, 90));
        var request = body(id, shelf(code, right, left));
        assertThat(status(send(request))).isEqualTo(400);
        assertThat(sendPhoto(request, bytes)).isEqualTo(201);
        var saved = objectMapper.readTree(jdbc.queryForObject(
                "select spines::text from vision_capture where scan_session_id=?", String.class, id));
        assertThat(saved.at("/0/polygon")).isEqualTo(objectMapper.valueToTree(points));
        assertThat(saved.at("/0/bbox/left").asInt()).isEqualTo(5);
        assertThat(saved.at("/1/polygon").isMissingNode()).isTrue();
        var drawn = ImageIO.read(root.resolve(id + "/annotated.jpg").toFile());
        assertThat(drawn.getRGB(30, 50) & 255).isGreaterThan(10);
        assertThat(drawn.getRGB(5, 50) & 255).isLessThan(10);
        assertThat(drawn.getRGB(90, 50) & 255).isGreaterThan(10);
        assertThat(sendPhoto(body(id, shelf(code, left, right)), bytes)).isEqualTo(200);
        left.put("polygon", List.of(List.of(31, 5), List.of(60, 95), List.of(30, 95)));
        assertThat(sendPhoto(request, bytes)).isEqualTo(409);
        left.remove("polygon");
        assertThat(sendPhoto(request, bytes)).isEqualTo(409);
    }

    @Test
    void rejectsMalformedOrUnrelatedPolygonsBeforeSaving() throws Exception {
        var fx = fixture(1);
        var bytes = jpeg(80);
        var entry = new java.util.HashMap<>(item(1, List.of(0, 0, 40, 100)));
        var body = body(fx.sessionId(), shelf(fx.shelfCodes().get(0), entry));
        var a = List.of(0, 0);
        var b = List.of(5, 5);
        for (Object third : new Object[]{List.of(10, 10), List.of(80, 10), List.of(0, 100), List.of(-1, 5),
                List.of(1), List.of(1, 2, 3), List.of("1", 2), List.of(1, 2.0), 4, null}) {
            entry.put("polygon", java.util.Arrays.asList(a, b, third));
            assertThat(sendPhoto(body, bytes)).isEqualTo(400);
        }
        for (var points : List.of(List.of(), List.of(a, b), java.util.Collections.nCopies(513, a),
                List.of(List.of(50, 0), List.of(60, 5), List.of(60, 6)))) {
            entry.put("polygon", points);
            assertThat(sendPhoto(body, bytes)).isEqualTo(400);
        }
        assertThat(observationCount(fx.sessionId())).isZero();
        assertThat(sessionStatus(fx.sessionId())).isEqualTo("IN_PROGRESS");
    }

    @Test
    void requiresVisionKeyAndDeviceToken() throws Exception {
        var fx = fixture(1);
        String code = fx.shelfCodes().get(0);
        String token = UUID.randomUUID().toString();
        jdbc.update("""
                insert into device_capture_job(session_id, shelf_id, shelf_code, phase, upload_token, expires_at)
                values(?, ?, ?, 'CLAIMED', cast(? as uuid), now() + interval '15 minutes')
                """, fx.sessionId(), fx.shelfIds().get(0), code, token);
        var result = body(fx.sessionId(), shelf(code, item(1, List.of(0, 0, 80, 100))));
        assertThat(status(mockMvc.perform(photo(result, jpeg(80))).andReturn())).isEqualTo(401);
        assertThat(sendPhoto(result, jpeg(80))).isEqualTo(409);
        assertThat(observationCount(fx.sessionId())).isZero();
        assertThat(status(mockMvc.perform(photo(result, jpeg(80)).header(HEADER, API_KEY)
                .header("X-Capture-Token", token)).andReturn())).isEqualTo(201);
    }

    private org.springframework.test.web.servlet.MvcResult catalog(long session, String code, String token)
            throws Exception {
        return mockMvc.perform(get("/api/vision/catalog").param("scanSessionId", Long.toString(session))
                .param("shelfCode", code).header(HEADER, API_KEY).header("X-Capture-Token", token)).andReturn();
    }

    private Map<String, Object> region(int order, Integer... refs) {
        int x = (order - 1) * 20;
        return Map.of("detectedOrder", order, "ocrText", "책등 " + order,
                "bbox", List.of(x, 0, x + 20, 100), "candidateRefs", List.of(refs));
    }

    private int submit(Object body, String token) throws Exception {
        return status(mockMvc.perform(photo(body, jpeg(160)).header(HEADER, API_KEY)
                .header("X-Capture-Token", token)).andReturn());
    }

    @Test
    void catalogRequiresClaimAndScopesCandidatesToCurrentSnapshot() throws Exception {
        var fx = fixture(1);
        long id = fx.sessionId();
        long shelfId = fx.shelfIds().get(0);
        String code = fx.shelfCodes().get(0);
        String token = UUID.randomUUID().toString();
        jdbc.update("""
                insert into device_capture_job(session_id, shelf_id, shelf_code, phase, upload_token, expires_at)
                values(?, ?, ?, 'CLAIMED', cast(? as uuid), now() + interval '15 minutes')
                """, id, shelfId, code, token);
        var first = bookRaw("001", "A", null, shelfId);
        bookRaw("002", "B", null, shelfId);
        bookRaw("003", "C", null, shelfId);
        bookRaw("004", "D", null, shelfId);
        book("R", null, shelfId, "DISPOSED");
        var loaned = book("L", null, shelfId, "NORMAL");
        jdbc.update("update book set loan_status='ON_LOAN' where book_id=?", loaned);
        assertThat(status(mockMvc.perform(get("/api/vision/catalog")).andReturn())).isEqualTo(401);
        assertThat(status(catalog(id, code, "wrong"))).isEqualTo(409);
        assertThat(status(catalog(id, "wrong", token))).isEqualTo(409);
        var snapshot = json(catalog(id, code, token)).path("data");
        assertThat(snapshot.path("books").size()).isEqualTo(4);
        assertThat(snapshot.toString()).doesNotContain("registrationNo", "bookId");
        String version = snapshot.path("catalogVersion").asString();
        var request = body(id, shelf(code, region(3, 2), region(1, 4), region(2, 1),
                region(4, 3), region(5, 1, 2), region(6)));
        request.put("catalogVersion", version);
        assertThat(status(send(request))).isEqualTo(400);
        var invalid = body(id, shelf(code, region(1, 5)));
        invalid.put("catalogVersion", version);
        assertThat(submit(invalid, token)).isEqualTo(400);
        jdbc.update("update book set title='수정' where book_id=?", first);
        assertThat(submit(request, token)).isEqualTo(409);
        assertThat(observationCount(id)).isZero();
        request.put("catalogVersion", json(catalog(id, code, token)).path("data").path("catalogVersion").asString());
        assertThat(submit(request, token)).isEqualTo(201);
        assertThat(submit(request, token)).isEqualTo(200);
        assertThat(count("select count(*) from book_observation where scan_session_id=? "
                + "and detected_order=1 and analysis_status='MISPLACED'", id)).isEqualTo(1);
        assertThat(count("select count(*) from book_observation where scan_session_id=? "
                + "and analysis_status='REVIEW_REQUIRED'", id)).isEqualTo(2);
        var rows = data(fetch(shelfUrl(id, shelfId))).path("observations");
        assertThat(rows.get(0).path("ocrText").asString()).isEqualTo("책등 1");
        var unresolved = rows.get(4);
        assertThat(unresolved.path("statusReason").asString()).isEqualTo("AMBIGUOUS_MATCH");
        assertThat(unresolved.path("ocrText").asString()).isEqualTo("책등 5");
        var detail = data(fetch(observationUrl(id, unresolved.path("observationId").asLong())));
        assertThat(detail.path("ocrText").asString()).isEqualTo("책등 5");
        assertThat(detail.path("candidates").size()).isEqualTo(2);
        var saved = json(catalog(id, code, token)).path("data");
        assertThat(saved.path("savedHash").asString()).hasSize(64);
        assertThat(saved.path("books").size()).isZero();
        request.put("shelves", List.of(shelf(code, region(3, 2), region(1, 4), region(2, 1),
                region(4, 3), region(5, 2, 1), region(6))));
        assertThat(submit(request, token)).isEqualTo(409);
    }

    @Test
    void invalidPhotoOrBoxesLeaveSessionWaiting() throws Exception {
        var fx = fixture(1);
        String code = fx.shelfCodes().get(0);
        Long id = fx.sessionId();
        for (var box : List.of(List.of(5, 1, 4, 20), List.of(1, 1, 81, 100), List.of(0, 1, 2),
                List.of(0.5, 1, 20, 20), List.of("0", 1, 20, 20), List.of(-1, 1, 20, 20))) {
            assertThat(sendPhoto(body(id, shelf(code, item(1, box))), jpeg(80))).isEqualTo(400);
        }
        assertThat(sendPhoto(body(id, shelf(code)), jpeg(80))).isEqualTo(400);
        assertThat(sendPhoto(body(id, shelf(code, Map.of("detectedOrder", 1, "ocrText", ""))), jpeg(80)))
                .isEqualTo(400);
        assertThat(sendPhoto(body(id, shelf(code, item(1, List.of(0, 0, 1, 1)))), new byte[]{1, 2})).isEqualTo(400);
        assertThat(sessionStatus(id)).isEqualTo("IN_PROGRESS");
        assertThat(observationCount(id)).isZero();
        assertThat(root.resolve(id.toString())).doesNotExist();
    }

    @Test
    void failedArchiveRollsBackScanAndNeverOverwritesFiles() throws Exception {
        var fx = fixture(1);
        var dir = Files.createDirectory(root.resolve(fx.sessionId().toString()));
        Files.writeString(dir.resolve("original.jpg"), "existing");
        var request = body(fx.sessionId(), shelf(fx.shelfCodes().get(0), item(1, List.of(5, 5, 50, 80))));
        assertThat(sendPhoto(request, jpeg(80))).isEqualTo(500);
        assertThat(Files.readString(dir.resolve("original.jpg"))).isEqualTo("existing");
        assertThat(sessionStatus(fx.sessionId())).isEqualTo("IN_PROGRESS");
        assertThat(observationCount(fx.sessionId())).isZero();
        assertThat(count("select count(*) from vision_capture where scan_session_id=?", fx.sessionId())).isZero();
    }
}
