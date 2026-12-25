package com.dailyupdates.media.application;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import com.dailyupdates.media.application.FileCleaner.UnreadableFileException;

import static com.dailyupdates.media.application.FileCleaner.startsWith;

/**
 * Keeps the picture, its colour profile and which way up it is. Drops everything else, including anything after the end
 * of the picture, where phones put extra images and video that carry details of their own.
 */
final class JpegCleaner {

    private static final int START = 0xD8;
    private static final int END = 0xD9;
    private static final int PICTURE_DATA = 0xDA;
    private static final int EXIF = 0xE1;
    private static final int COMMENT = 0xFE;
    private static final int ORIENTATION_TAG = 0x0112;

    private JpegCleaner() {
    }

    static byte[] clean(byte[] in) {
        if (in.length < 4 || unsigned(in, 0) != 0xFF || unsigned(in, 1) != START) {
            throw new UnreadableFileException("It doesn't start like a JPEG");
        }
        var out = new ByteArrayOutputStream(in.length);
        out.write(in, 0, 2);
        boolean hasPicture = false;
        int position = 2;
        while (position < in.length) {
            if (unsigned(in, position) != 0xFF) {
                throw new UnreadableFileException("It has data where a marker should be");
            }
            int marker = unsigned(in, position + 1);
            if (marker == 0xFF) { // padding
                position++;
                continue;
            }
            if (marker == END) {
                break;
            }
            int end = position + 2 + (unsigned(in, position + 2) << 8 | unsigned(in, position + 3));
            if (end < position + 4 || end > in.length) {
                throw new UnreadableFileException("A section is longer than the file");
            }
            if (marker == EXIF && startsWith(in, position + 4, "Exif")) {
                writeOrientation(out, orientation(in, position + 10, end));
            } else if (isPartOfPicture(marker, in, position + 4)) {
                out.write(in, position, end - position);
            }
            position = end;
            if (marker == PICTURE_DATA) {
                hasPicture = true;
                int next = endOfPictureData(in, position);
                out.write(in, position, next - position);
                position = next;
            }
        }
        if (!hasPicture) {
            throw new UnreadableFileException("It has no picture in it");
        }
        out.write(0xFF);
        out.write(END);
        return out.toByteArray();
    }

    private static boolean isPartOfPicture(int marker, byte[] in, int data) {
        if (marker < 0xE0 || marker > 0xEF) {
            return marker != COMMENT;
        }
        return startsWith(in, data, "JFIF") || startsWith(in, data, "ICC_PROFILE") || startsWith(in, data, "Adobe");
    }

    /** Picture data runs until a marker. In it, FF 00 is an escaped FF, and FF D0 to FF D7 are part of the data. */
    private static int endOfPictureData(byte[] in, int position) {
        for (int i = position; i + 1 < in.length; i++) {
            if (unsigned(in, i) == 0xFF) {
                int next = unsigned(in, i + 1);
                if (next != 0x00 && next != 0xFF && (next < 0xD0 || next > 0xD7)) {
                    return i;
                }
            }
        }
        return in.length;
    }

    /** From 1 to 8, where 1 means the picture is stored the right way up. */
    private static int orientation(byte[] in, int start, int end) {
        if (end - start < 8) {
            return 1;
        }
        ByteBuffer exif = ByteBuffer.wrap(in, start, end - start).slice();
        exif.order(exif.get(0) == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        int directory = exif.getInt(4);
        if (directory < 8 || directory > exif.limit() - 2) {
            return 1;
        }
        int entries = Short.toUnsignedInt(exif.getShort(directory));
        for (int i = 0; i < entries && directory + 2 + (i + 1) * 12 <= exif.limit(); i++) {
            int entry = directory + 2 + i * 12;
            if (Short.toUnsignedInt(exif.getShort(entry)) == ORIENTATION_TAG) {
                int value = Short.toUnsignedInt(exif.getShort(entry + 8));
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    /** Writes an Exif section with nothing in it but the orientation. Without it, most phone photos would lie on their side. */
    private static void writeOrientation(ByteArrayOutputStream out, int orientation) {
        if (orientation == 1) {
            return;
        }
        ByteBuffer section = ByteBuffer.allocate(36)
                .put((byte) 0xFF).put((byte) EXIF).putShort((short) 34)
                .put("Exif\0\0".getBytes(StandardCharsets.US_ASCII))
                .put("MM".getBytes(StandardCharsets.US_ASCII)).putShort((short) 42).putInt(8)
                .putShort((short) 1) // one entry
                .putShort((short) ORIENTATION_TAG).putShort((short) 3).putInt(1).putShort((short) orientation).putShort((short) 0)
                .putInt(0);
        out.writeBytes(section.array());
    }

    private static int unsigned(byte[] in, int position) {
        return in[position] & 0xFF;
    }
}
