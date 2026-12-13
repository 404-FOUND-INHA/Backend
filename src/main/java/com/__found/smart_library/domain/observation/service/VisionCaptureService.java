package com.__found.smart_library.domain.observation.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.__found.smart_library.domain.observation.dto.ShelfCaptureResponse;
import com.__found.smart_library.domain.observation.dto.ShelfCaptureResponse.Spine;
import com.__found.smart_library.domain.observation.dto.VisionResultRequest;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import com.__found.smart_library.domain.observation.entity.ObservationStatusReason;
import com.__found.smart_library.domain.observation.repository.BookObservationRepository;
import com.__found.smart_library.domain.observation.service.ShelfPhoto.Box;
import com.__found.smart_library.domain.observation.service.VisionObservationService.ReceiveResult;
import com.__found.smart_library.domain.scan.service.ScanSessionDeleteService.SessionDeleted;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import java.awt.Shape;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

@Service
@Slf4j
public class VisionCaptureService {
    private final VisionObservationService observations;
    private final BookObservationRepository books;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Path root;

    public VisionCaptureService(VisionObservationService observations, BookObservationRepository books,
                                JdbcTemplate db, ObjectMapper json, @Value("${app.vision.capture-dir}") Path root) {
        this.observations = observations;
        this.books = books;
        this.db = db;
        this.json = json;
        this.root = root;
    }

    /** 촬영 당시의 OCR·분석 값과 파일 경로는 제외하고, 선택에 필요한 위치만 반환한다. */
    @Transactional(readOnly = true)
    public Optional<ShelfCaptureResponse> capture(long sessionId, long shelfId) {
        return db.query("""
                select image_width, image_height, spines::text from vision_capture
                where scan_session_id = ? and shelf_id = ?
                """, (rs, row) -> new ShelfCaptureResponse(rs.getInt(1), rs.getInt(2),
                List.of(json.readValue(rs.getString(3), Spine[].class))), sessionId, shelfId)
                .stream().findFirst();
    }

    @Transactional(readOnly = true)
    public Optional<Path> original(long sessionId, long shelfId) {
        boolean exists = Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from vision_capture where scan_session_id = ? and shelf_id = ?)
                """, Boolean.class, sessionId, shelfId));
        if (!exists) return Optional.empty();
        Path path = root.resolve(Long.toString(sessionId)).resolve("original.jpg");
        return Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                ? Optional.of(path) : Optional.empty();
    }

    private record Geometry(Box box, Shape outline, VisionResultRequest.Observation entry) {}

    record Region(long observationId, int detectedOrder, Box bbox, String spineText, Long bookId,
                  ObservationAnalysisStatus status, ObservationStatusReason reason,
                  @JsonInclude(JsonInclude.Include.NON_NULL) String catalogVersion,
                  @JsonInclude(JsonInclude.Include.NON_NULL) List<Integer> candidateRefs,
                  @JsonInclude(JsonInclude.Include.NON_NULL) List<List<Integer>> polygon) {}

    /** 관측과 사진 보관은 같은 회차 잠금 및 트랜잭션을 사용한다. */
    @Transactional
    public ReceiveResult receive(VisionResultRequest request, String token, MultipartFile image) {
        if (request.shelves().size() != 1 || request.shelves().get(0).observations().isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "서가 한 곳의 사진과 책등 정보가 필요합니다.");
        }
        try {
            var photo = ShelfPhoto.read(image);
            Map<Integer, Geometry> geometry = new HashMap<>();
            for (var entry : request.shelves().get(0).observations()) {
                Box box = photo.box(entry);
                geometry.put(entry.detectedOrder(), new Geometry(box, photo.outline(box, entry.polygon()), entry));
            }
            // 기존 수신 경로가 토큰, 중복 순번, 회차 상태와 재전송된 관측을 검증한다.
            var receipt = observations.receivePhoto(request, token);
            long session = request.scanSessionId();
            var rows = books.findByScanSessionIdOrderByDetectedOrderAsc(session);
            var regions = new ArrayList<Region>();
            for (var row : rows) {
                Geometry spine = geometry.get(row.getDetectedOrder());
                regions.add(new Region(row.getId(), row.getDetectedOrder(), spine.box(), row.getOcrText(),
                        row.getBookId(), row.getAnalysisStatus(), row.getStatusReason(),
                        request.catalogVersion(), spine.entry().candidateRefs(), spine.entry().polygon()));
                if (receipt.created()) photo.annotate(spine.outline(), row.getAnalysisStatus());
            }
            String spines = json.writeValueAsString(regions);
            String hash = photo.sha256();
            if (!receipt.created()) {
                boolean identical = Boolean.TRUE.equals(db.queryForObject("""
                        select exists(select 1 from vision_capture
                            where scan_session_id=? and image_sha256=? and spines=cast(? as jsonb))
                        """, Boolean.class, session, hash, spines));
                if (!identical) throw new BusinessException(ErrorCode.SCAN_RESULT_CONFLICT);
                return receipt;
            }
            db.update("""
                    insert into vision_capture(scan_session_id, shelf_id, image_sha256, original_path,
                        annotated_path, image_width, image_height, spines) values (?,?,?,?,?,?,?,cast(? as jsonb))
                    """, session, rows.get(0).getDetectedShelfId(), hash, session + "/original.jpg",
                    session + "/annotated.jpg", photo.image().getWidth(), photo.image().getHeight(), spines);
            saveFiles(session, photo);
            return receipt;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void saveFiles(long session, ShelfPhoto photo) throws IOException {
        Files.createDirectories(root);
        Path dir = Files.createDirectory(root.resolve(Long.toString(session)));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) remove(session);
            }
        });
        Files.write(dir.resolve("original.jpg"), photo.original(), StandardOpenOption.CREATE_NEW);
        photo.writeAnnotated(dir.resolve("annotated.jpg"));
    }

    @TransactionalEventListener
    void onDelete(SessionDeleted event) {
        remove(event.sessionId());
    }

    private void remove(long session) {
        Path dir = root.resolve(Long.toString(session));
        try {
            Files.deleteIfExists(dir.resolve("original.jpg"));
            Files.deleteIfExists(dir.resolve("annotated.jpg"));
            Files.deleteIfExists(dir);
        } catch (IOException e) {
            log.warn("회차 {} 사진 삭제 실패", session, e);
        }
    }
}
