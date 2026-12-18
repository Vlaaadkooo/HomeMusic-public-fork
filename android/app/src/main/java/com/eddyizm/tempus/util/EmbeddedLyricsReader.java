package com.eddyizm.tempus.util;

import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Minimal reader for lyrics embedded in common audio tags: ID3v2 USLT, FLAC/Vorbis comments,
 * Ogg Vorbis/Opus comments and MP4 {@code ©lyr}. Returns plain text or null; never throws.
 */
public final class EmbeddedLyricsReader {
    private static final int MAX_METADATA_BYTES = 16 * 1024 * 1024;

    private EmbeddedLyricsReader() {
    }

    @Nullable
    public static String read(@Nullable InputStream input) {
        if (input == null) return null;
        try {
            byte[] data = readUpTo(input);
            return parse(data);
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    static String parse(@Nullable byte[] data) {
        if (data == null || data.length < 4) return null;
        String result = null;
        if (startsWith(data, 0, "ID3")) {
            result = parseId3v2(data);
        } else if (startsWith(data, 0, "fLaC")) {
            result = parseFlac(data);
        } else if (startsWith(data, 0, "OggS")) {
            result = parseOgg(data);
        }
        if (!hasText(result) && !startsWith(data, 0, "ID3")) {
            result = parseMp4Lyrics(data);
        }
        return hasText(result) ? result.trim() : null;
    }

    private static byte[] readUpTo(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while (total < MAX_METADATA_BYTES && (read = input.read(buffer, 0, Math.min(buffer.length, MAX_METADATA_BYTES - total))) != -1) {
            out.write(buffer, 0, read);
            total += read;
        }
        return out.toByteArray();
    }

    @Nullable
    private static String parseId3v2(byte[] data) {
        if (data.length < 10) return null;
        int version = data[3] & 0xff;
        int flags = data[5] & 0xff;
        int tagSize = syncSafeInt(data, 6);
        if (tagSize <= 0) return null;
        int tagEnd = Math.min(data.length, 10 + tagSize);
        int offset = 10;
        if ((flags & 0x40) != 0 && offset + 4 <= tagEnd && version >= 3) {
            int extSize = version == 4 ? syncSafeInt(data, offset) : readIntBE(data, offset);
            offset += version == 4 ? Math.max(0, extSize) : 4 + Math.max(0, extSize);
        }

        while (offset < tagEnd) {
            String frameId;
            int frameSize;
            int headerSize;
            if (version == 2) {
                if (offset + 6 > tagEnd) break;
                frameId = ascii(data, offset, 3);
                frameSize = readUIntBE(data, offset + 3, 3);
                headerSize = 6;
            } else {
                if (offset + 10 > tagEnd) break;
                frameId = ascii(data, offset, 4);
                frameSize = version == 4 ? syncSafeInt(data, offset + 4) : readIntBE(data, offset + 4);
                headerSize = 10;
            }
            if (frameSize <= 0 || offset + headerSize + frameSize > tagEnd) break;
            if ("USLT".equals(frameId) || "ULT".equals(frameId)) {
                String text = parseUsltFrame(data, offset + headerSize, frameSize);
                if (hasText(text)) return text;
            }
            offset += headerSize + frameSize;
        }
        return null;
    }

    @Nullable
    private static String parseUsltFrame(byte[] data, int start, int length) {
        int end = Math.min(data.length, start + length);
        if (start + 4 > end) return null;
        int encoding = data[start] & 0xff;
        int pos = start + 4;
        if (encoding == 0 || encoding == 3) {
            while (pos < end && data[pos] != 0) pos++;
            pos++;
        } else {
            while (pos + 1 < end) {
                if (data[pos] == 0 && data[pos + 1] == 0) {
                    pos += 2;
                    break;
                }
                pos += 2;
            }
        }
        if (pos >= end) return null;
        return decodeText(data, pos, end - pos, encoding);
    }

    @Nullable
    private static String parseFlac(byte[] data) {
        int offset = 4;
        while (offset + 4 <= data.length) {
            int header = data[offset] & 0xff;
            boolean last = (header & 0x80) != 0;
            int type = header & 0x7f;
            int size = readUIntBE(data, offset + 1, 3);
            offset += 4;
            if (offset + size > data.length) size = data.length - offset;
            if (type == 4) {
                String comment = parseVorbisComment(data, offset, size);
                if (hasText(comment)) return comment;
            }
            offset += size;
            if (last) break;
        }
        return null;
    }

    @Nullable
    private static String parseOgg(byte[] data) {
        for (int i = 0; i + 8 <= data.length; i++) {
            if (matches(data, i, "OpusTags")) {
                String comment = parseVorbisComment(data, i + 8, data.length - (i + 8));
                if (hasText(comment)) return comment;
            }
            if (i + 7 <= data.length && data[i] == 0x03 && matches(data, i + 1, "vorbis")) {
                String comment = parseVorbisComment(data, i + 7, data.length - (i + 7));
                if (hasText(comment)) return comment;
            }
        }
        return null;
    }

    @Nullable
    private static String parseVorbisComment(byte[] data, int start, int length) {
        int end = Math.min(data.length, start + length);
        int pos = start;
        if (pos + 4 > end) return null;
        int vendorLength = readIntLE(data, pos);
        pos += 4;
        if (vendorLength < 0 || pos + vendorLength > end) return null;
        pos += vendorLength;
        if (pos + 4 > end) return null;
        int count = readIntLE(data, pos);
        pos += 4;
        if (count < 0) return null;
        for (int i = 0; i < count && pos + 4 <= end; i++) {
            int commentLength = readIntLE(data, pos);
            pos += 4;
            if (commentLength < 0 || pos + commentLength > end) break;
            String comment = new String(data, pos, commentLength, StandardCharsets.UTF_8);
            pos += commentLength;
            int equals = comment.indexOf('=');
            if (equals <= 0) continue;
            String key = comment.substring(0, equals).trim().toUpperCase(Locale.ROOT);
            if ("LYRICS".equals(key) || "UNSYNCEDLYRICS".equals(key) || "UNSYNCED LYRICS".equals(key) || "LYRIC".equals(key)) {
                String value = comment.substring(equals + 1);
                if (hasText(value)) return value;
            }
        }
        return null;
    }

    @Nullable
    private static String parseMp4Lyrics(byte[] data) {
        byte[] lyricType = new byte[]{(byte) 0xa9, 'l', 'y', 'r'};
        for (int i = 0; i + 20 <= data.length; i++) {
            if (!matches(data, i, lyricType)) continue;
            int childSize = readIntBE(data, i + 4);
            if (childSize < 16 || i + 4 + childSize > data.length) continue;
            if (!matches(data, i + 8, "data")) continue;
            int payloadStart = i + 20;
            int payloadEnd = i + 4 + childSize;
            if (payloadEnd > payloadStart) {
                return new String(data, payloadStart, payloadEnd - payloadStart, StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    @Nullable
    private static String decodeText(byte[] data, int start, int length, int encoding) {
        if (length <= 0) return null;
        try {
            if (encoding == 0) return new String(data, start, length, StandardCharsets.ISO_8859_1);
            if (encoding == 1) return new String(data, start, length, StandardCharsets.UTF_16);
            if (encoding == 2) return new String(data, start, length, StandardCharsets.UTF_16BE);
            if (encoding == 3) return new String(data, start, length, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
        return null;
    }

    private static boolean hasText(@Nullable String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static boolean startsWith(byte[] data, int offset, String text) {
        if (offset < 0 || offset + text.length() > data.length) return false;
        for (int i = 0; i < text.length(); i++) {
            if ((data[offset + i] & 0xff) != (text.charAt(i) & 0xff)) return false;
        }
        return true;
    }

    private static boolean matches(byte[] data, int offset, String text) {
        return startsWith(data, offset, text);
    }

    private static boolean matches(byte[] data, int offset, byte[] pattern) {
        if (offset < 0 || offset + pattern.length > data.length) return false;
        for (int i = 0; i < pattern.length; i++) {
            if (data[offset + i] != pattern[i]) return false;
        }
        return true;
    }

    private static String ascii(byte[] data, int offset, int length) {
        return new String(data, offset, length, StandardCharsets.ISO_8859_1);
    }

    private static int syncSafeInt(byte[] data, int offset) {
        if (offset + 4 > data.length) return 0;
        return ((data[offset] & 0x7f) << 21)
                | ((data[offset + 1] & 0x7f) << 14)
                | ((data[offset + 2] & 0x7f) << 7)
                | (data[offset + 3] & 0x7f);
    }

    private static int readIntBE(byte[] data, int offset) {
        if (offset + 4 > data.length) return 0;
        return ((data[offset] & 0xff) << 24)
                | ((data[offset + 1] & 0xff) << 16)
                | ((data[offset + 2] & 0xff) << 8)
                | (data[offset + 3] & 0xff);
    }

    private static int readUIntBE(byte[] data, int offset, int length) {
        int value = 0;
        for (int i = 0; i < length; i++) {
            value = (value << 8) | (data[offset + i] & 0xff);
        }
        return value;
    }

    private static int readIntLE(byte[] data, int offset) {
        if (offset + 4 > data.length) return 0;
        return (data[offset] & 0xff)
                | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16)
                | ((data[offset + 3] & 0xff) << 24);
    }
}
