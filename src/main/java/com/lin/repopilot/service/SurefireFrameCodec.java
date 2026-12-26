package com.lin.repopilot.service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Bounded transport framing for Surefire XML reports carried on container stdout. The container is
 * started with {@code --rm} on a tmpfs workspace, so reports cannot be copied after exit; emitting a
 * bounded base64 frame before exit works without changing mounts or host files. Framing lines:
 * {@code M <fileCount> <rawBytes> <oversize 0|1>}, then {@code F <size> <base64>} per file, then {@code E}.
 */
public final class SurefireFrameCodec {

    public static final String BEGIN_MARKER = "__RP_SUREFIRE_V1_BEGIN__";
    public static final String END_MARKER = "__RP_SUREFIRE_V1_END__";

    public static final int MAX_FILES = 200;
    public static final int MAX_FILE_BYTES = 131_072;
    public static final int MAX_TOTAL_BYTES = 131_072;

    /**
     * Raw combined-output budget: 128 KB head (Maven errors) + 160 KB tail (Surefire frame).
     * A near-cap 128 KB raw frame expands past 160 KB in base64; if cut off by the tail it fails
     * closed to NOT_AVAILABLE (never a partial pass).
     */
    public static final int HEAD_COLLECT_BYTES = 131_072;
    public static final int TAIL_COLLECT_BYTES = 160 * 1024;

    private SurefireFrameCodec() {
    }

    public record FrameParts(String logOutput, String frame) {
    }

    public record DecodedFrame(boolean oversize, List<byte[]> files) {
    }

    /** Splits combined stdout/stderr into log text (frame removed) and the last complete/partial frame. */
    public static FrameParts extract(String combined) {
        if (combined == null || combined.isEmpty()) {
            return new FrameParts(combined, null);
        }
        int begin = combined.lastIndexOf(BEGIN_MARKER);
        if (begin < 0) {
            return new FrameParts(combined, null);
        }
        int contentStart = begin + BEGIN_MARKER.length();
        int end = combined.indexOf(END_MARKER, contentStart);
        if (end >= 0) {
            String frame = combined.substring(contentStart, end);
            String log = combined.substring(0, begin) + combined.substring(end + END_MARKER.length());
            return new FrameParts(log, frame);
        }
        // Unterminated frame (e.g. hard timeout): keep the partial body for FRAME_INVALID diagnosis.
        return new FrameParts(combined.substring(0, begin), combined.substring(contentStart));
    }

    /** Decodes and validates the line-based frame. Throws IllegalArgumentException when malformed. */
    public static DecodedFrame decode(String frame) {
        if (frame == null || frame.isBlank()) {
            throw new IllegalArgumentException("Surefire 回传帧为空");
        }
        String normalized = frame.replace("\r\n", "\n").replace('\r', '\n').strip();
        String[] rawLines = normalized.split("\n", -1);
        int lineCount = rawLines.length;
        while (lineCount > 0 && rawLines[lineCount - 1].isEmpty()) {
            lineCount--;
        }
        if (lineCount < 2) {
            throw new IllegalArgumentException("Surefire 回传帧行数不足");
        }
        String[] header = rawLines[0].split(" ", -1);
        if (header.length != 4 || !"M".equals(header[0])) {
            throw new IllegalArgumentException("Surefire 回传帧头格式错误");
        }
        int count;
        long declaredBytes;
        int oversizeFlag;
        try {
            count = Integer.parseInt(header[1]);
            declaredBytes = Long.parseLong(header[2]);
            oversizeFlag = Integer.parseInt(header[3]);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Surefire 回传帧头数值非法");
        }
        if (count < 0 || count > MAX_FILES || declaredBytes < 0 || declaredBytes > MAX_TOTAL_BYTES
                || (oversizeFlag != 0 && oversizeFlag != 1)) {
            throw new IllegalArgumentException("Surefire 回传帧超出有界范围或 oversize 标记非法");
        }
        if (lineCount != count + 2 || !"E".equals(rawLines[lineCount - 1])) {
            throw new IllegalArgumentException("Surefire 回传帧不完整（文件数或结束行不匹配）");
        }
        List<byte[]> files = new ArrayList<>(count);
        long sumBytes = 0L;
        Base64.Decoder decoder = Base64.getDecoder();
        for (int i = 1; i <= count; i++) {
            String[] row = rawLines[i].split(" ", -1);
            if (row.length != 3 || !"F".equals(row[0])) {
                throw new IllegalArgumentException("Surefire 回传帧文件行格式错误");
            }
            int size;
            byte[] bytes;
            try {
                size = Integer.parseInt(row[1]);
                bytes = decoder.decode(row[2]);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Surefire 回传帧 base64 解码失败");
            }
            if (size <= 0 || size > MAX_FILE_BYTES || bytes.length != size) {
                throw new IllegalArgumentException("Surefire 回传帧文件字节数不匹配");
            }
            sumBytes += bytes.length;
            if (sumBytes > MAX_TOTAL_BYTES) {
                throw new IllegalArgumentException("Surefire 回传帧累计字节超限");
            }
            files.add(bytes);
        }
        if (sumBytes != declaredBytes) {
            throw new IllegalArgumentException("Surefire 回传帧声明字节数与实际不符");
        }
        return new DecodedFrame(oversizeFlag == 1, files);
    }
}
