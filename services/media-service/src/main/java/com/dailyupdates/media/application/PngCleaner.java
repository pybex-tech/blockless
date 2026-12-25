package com.dailyupdates.media.application;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

import com.dailyupdates.media.application.FileCleaner.UnreadableFileException;

/** Keeps only the parts of a PNG that affect how it looks. */
final class PngCleaner {

    private static final byte[] START = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    private static final Set<String> KEPT = Set.of("IHDR", "PLTE", "IDAT", "IEND", "tRNS",
            "gAMA", "cHRM", "sRGB", "iCCP", "cICP", "sBIT", "bKGD", "pHYs");

    private PngCleaner() {
    }

    static byte[] clean(byte[] content) {
        if (content.length < START.length || !Arrays.equals(content, 0, START.length, START, 0, START.length)) {
            throw new UnreadableFileException("It doesn't start like a PNG");
        }
        ByteBuffer in = ByteBuffer.wrap(content).position(START.length);
        var out = new ByteArrayOutputStream(content.length);
        out.writeBytes(START);
        boolean hasPicture = false;
        while (true) {
            int start = in.position();
            int length = in.getInt();
            byte[] name = new byte[4];
            in.get(name);
            String type = new String(name, StandardCharsets.US_ASCII);
            if (length < 0 || length > in.remaining() - 4) {
                throw new UnreadableFileException("A section is longer than the file");
            }
            in.position(in.position() + length + 4); // the data and its checksum
            if (KEPT.contains(type)) {
                out.write(content, start, in.position() - start);
            }
            hasPicture |= type.equals("IDAT");
            if (type.equals("IEND")) {
                if (!hasPicture) {
                    throw new UnreadableFileException("It has no picture in it");
                }
                return out.toByteArray();
            }
        }
    }
}
