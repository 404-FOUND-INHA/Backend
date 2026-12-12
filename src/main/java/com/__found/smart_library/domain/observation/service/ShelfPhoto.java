package com.__found.smart_library.domain.observation.service;

import com.__found.smart_library.domain.observation.dto.VisionResultRequest.Observation;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.http.MediaType;
import org.springframework.web.multipart.MultipartFile;

/** 원본의 좌상단 기준 픽셀 좌표. right, bottom은 영역에 포함되지 않는다. */
record ShelfPhoto(byte[] original, BufferedImage image) {
    record Box(int left, int top, int right, int bottom) {}

    static ShelfPhoto read(MultipartFile file) throws IOException {
        if (file.getSize() > 16 * 1024 * 1024) throw new BusinessException(ErrorCode.SCAN_PHOTO_TOO_LARGE);
        if (!MediaType.IMAGE_JPEG_VALUE.equalsIgnoreCase(file.getContentType())) throw invalid();
        byte[] bytes = file.getBytes();
        if (bytes.length < 4 || bytes[0] != (byte) 0xff || bytes[1] != (byte) 0xd8
                || bytes[bytes.length - 2] != (byte) 0xff || bytes[bytes.length - 1] != (byte) 0xd9) throw invalid();
        var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(input);
            if ((long) reader.getWidth(0) * reader.getHeight(0) > 16_000_000) {
                throw new BusinessException(ErrorCode.SCAN_PHOTO_TOO_LARGE);
            }
            return new ShelfPhoto(bytes, reader.read(0));
        } catch (IOException | IllegalArgumentException e) {
            throw invalid();
        } finally {
            reader.dispose();
        }
    }

    private static BusinessException invalid() {
        return new BusinessException(ErrorCode.INVALID_INPUT, "유효한 JPEG 사진이 필요합니다.");
    }

    Box box(Observation observation) {
        List<Integer> b = observation.bbox();
        if (b == null || b.size() != 4 || b.get(0) < 0 || b.get(1) < 0
                || b.get(2) > image.getWidth() || b.get(3) > image.getHeight()
                || b.get(0) >= b.get(2) || b.get(1) >= b.get(3)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "책등 좌표가 없거나 이미지 범위를 벗어났습니다.");
        }
        return new Box(b.get(0), b.get(1), b.get(2), b.get(3));
    }

    String sha256() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    void annotate(Box box, ObservationAnalysisStatus status) {
        Color color = switch (status) {
            case NORMAL -> new Color(0x16a366);
            case MISPLACED -> new Color(0xffc400);
            case REVIEW_REQUIRED -> new Color(0x202124);
        };
        int line = Math.max(2, image.getWidth() / 480);
        int width = box.right() - box.left() - 1;
        int height = box.bottom() - box.top() - 1;
        var g = image.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(line + 2));
            g.drawRect(box.left(), box.top(), width, height);
            g.setColor(color);
            g.setStroke(new BasicStroke(line));
            g.drawRect(box.left(), box.top(), width, height);
        } finally {
            g.dispose();
        }
    }

    void writeAnnotated(Path path) throws IOException {
        if (!ImageIO.write(image, "jpeg", path.toFile())) throw new IOException("JPEG writer missing");
    }
}
