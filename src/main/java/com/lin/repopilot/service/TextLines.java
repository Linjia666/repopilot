package com.lin.repopilot.service;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;

public final class TextLines {

    private TextLines() {
    }

    public static String decodeUtf8(byte[] bytes) throws CharacterCodingException {
        String text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }
        return text;
    }

    public static boolean containsNul(String text) {
        return text.indexOf('\0') >= 0;
    }

    public static List<String> lines(String content) {
        if (content == null || content.isEmpty()) {
            return List.of();
        }
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        int end = normalized.length();
        if (normalized.charAt(end - 1) == '\n') {
            end--;
        }
        return List.of(normalized.substring(0, end).split("\n", -1));
    }

    public static int lineCount(String content) {
        return lines(content).size();
    }
}
