package com.dailyupdates.media.application;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.dailyupdates.media.application.FileCleaner.UnreadableFileException;

/**
 * A HEIC file is a set of nested boxes that point at each other by position. So this blanks the hidden details where they
 * are instead of cutting them out. Which way up the picture is lies elsewhere in the file and isn't affected.
 * The format is ISO/IEC 14496-12 and 23008-12.
 */
final class HeicCleaner {

    private static final Set<String> BRANDS = Set.of("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1");
    private static final Set<String> KEPT = Set.of("ftyp", "meta", "mdat", "free", "skip");
    /** Items that are pictures, or say how to combine pictures. Anything else is blanked. */
    private static final Set<String> PICTURES = Set.of("hvc1", "hev1", "lhv1", "av01", "jpeg", "grid", "iovl", "iden", "tmap");
    /** An Exif block with no entries, which readers accept as "nothing here". */
    private static final byte[] EMPTY_EXIF = {0, 0, 0, 0, 'M', 'M', 0, 42, 0, 0, 0, 8, 0, 0, 0, 0, 0, 0};

    private record Box(String type, int start, int data, int end) {
    }

    private final byte[] bytes;
    private final ByteBuffer in;

    private HeicCleaner(byte[] content) {
        this.bytes = content.clone();
        this.in = ByteBuffer.wrap(bytes);
    }

    static byte[] clean(byte[] content) {
        return new HeicCleaner(content).clean();
    }

    private byte[] clean() {
        Box fileType = box(0, bytes.length);
        if (!fileType.type().equals("ftyp") || !hasHeicBrand(fileType)) {
            throw new UnreadableFileException("It doesn't start like a HEIC file");
        }
        boolean hasPicture = false;
        for (int position = 0; position < bytes.length; ) {
            Box box = box(position, bytes.length);
            if (box.type().equals("meta")) {
                blankDetails(box);
                hasPicture = true;
            } else if (!KEPT.contains(box.type())) { // such as the video of a "motion photo"
                blankBox(box);
            }
            position = box.end();
        }
        if (!hasPicture) {
            throw new UnreadableFileException("It has no picture in it");
        }
        return bytes;
    }

    private boolean hasHeicBrand(Box fileType) {
        for (int position = fileType.data(); position + 4 <= fileType.end(); position += 4) {
            if (position != fileType.data() + 4 && BRANDS.contains(text(position))) { // skips the version number
                return true;
            }
        }
        return false;
    }

    private void blankDetails(Box meta) {
        Map<String, Box> parts = new HashMap<>();
        for (int position = meta.data() + 4; position < meta.end(); ) {
            Box box = box(position, meta.end());
            parts.put(box.type(), box);
            position = box.end();
        }
        if (!parts.containsKey("iinf") || !parts.containsKey("iloc")) {
            throw new UnreadableFileException("It has no list of contents");
        }
        Map<Integer, String> details = detailItems(parts.get("iinf"));
        Set<Integer> blanked = blankItems(parts.get("iloc"), parts.get("idat"), details);
        if (!blanked.containsAll(details.keySet())) {
            throw new UnreadableFileException("It has details that can't be found");
        }
    }

    /** The items that hold details rather than pictures, by ID. */
    private Map<Integer, String> detailItems(Box list) {
        in.position(list.data());
        int version = in.getInt() >>> 24;
        int count = version == 0 ? Short.toUnsignedInt(in.getShort()) : in.getInt();
        Map<Integer, String> details = new HashMap<>();
        int position = in.position();
        for (int i = 0; i < count; i++) {
            Box entry = box(position, list.end());
            in.position(entry.data());
            int entryVersion = in.getInt() >>> 24;
            if (entryVersion < 2) {
                throw new UnreadableFileException("Its list of contents is in a format too old to check");
            }
            int id = entryVersion == 2 ? Short.toUnsignedInt(in.getShort()) : in.getInt();
            in.getShort(); // protection, not used
            String type = text(in.position());
            if (!PICTURES.contains(type)) {
                details.put(id, type);
            }
            position = entry.end();
        }
        return details;
    }

    private Set<Integer> blankItems(Box locations, Box inlineData, Map<Integer, String> details) {
        in.position(locations.data());
        int version = in.getInt() >>> 24;
        int sizes = Short.toUnsignedInt(in.getShort());
        int offsetSize = sizes >> 12;
        int lengthSize = sizes >> 8 & 0xF;
        int baseSize = sizes >> 4 & 0xF;
        int indexSize = version == 0 ? 0 : sizes & 0xF;
        int count = version < 2 ? Short.toUnsignedInt(in.getShort()) : in.getInt();
        Set<Integer> blanked = new HashSet<>();
        for (int i = 0; i < count; i++) {
            int id = version < 2 ? Short.toUnsignedInt(in.getShort()) : in.getInt();
            int method = version == 0 ? 0 : in.getShort() & 0xF;
            int otherFile = in.getShort();
            long base = number(baseSize);
            int parts = Short.toUnsignedInt(in.getShort());
            if (!details.containsKey(id)) { // skipped in one go, so a made-up count can't keep us busy
                in.position(in.position() + parts * (indexSize + offsetSize + lengthSize));
                continue;
            }
            for (int part = 0; part < parts; part++) {
                number(indexSize);
                long offset = base + number(offsetSize);
                long length = number(lengthSize);
                if (method > 1 || otherFile != 0 || length == 0 || (method == 1 && inlineData == null)) {
                    throw new UnreadableFileException("Its details are stored in a way that can't be cleaned");
                }
                blank(details.get(id), offset + (method == 1 ? inlineData.data() : 0), length, parts == 1);
                blanked.add(id);
            }
        }
        return blanked;
    }

    private void blank(String type, long position, long size, boolean whole) {
        if (position < 0 || position > bytes.length || size < 0 || size > bytes.length - position) {
            throw new UnreadableFileException("Its details lie outside the file");
        }
        int start = (int) position;
        int length = (int) size;
        Arrays.fill(bytes, start, start + length, type.equals("Exif") ? 0 : (byte) ' ');
        if (type.equals("Exif") && whole && length >= EMPTY_EXIF.length) {
            System.arraycopy(EMPTY_EXIF, 0, bytes, start, EMPTY_EXIF.length);
        }
    }

    /** Turns a box into unused space of the same size. */
    private void blankBox(Box box) {
        System.arraycopy("free".getBytes(StandardCharsets.US_ASCII), 0, bytes, box.start() + 4, 4);
        Arrays.fill(bytes, box.data(), box.end(), (byte) 0);
    }

    private Box box(int start, int limit) {
        long size = Integer.toUnsignedLong(in.getInt(start));
        int data = start + 8;
        if (size == 1) {
            size = in.getLong(start + 8);
            data = start + 16;
        } else if (size == 0) { // runs to the end
            size = limit - start;
        }
        if (size < data - start || size > limit - start) {
            throw new UnreadableFileException("A box is longer than the file");
        }
        return new Box(text(start + 4), start, data, (int) (start + size));
    }

    private long number(int size) {
        return switch (size) {
            case 0 -> 0;
            case 4 -> Integer.toUnsignedLong(in.getInt());
            case 8 -> in.getLong();
            default -> throw new UnreadableFileException("It uses a number size that doesn't exist");
        };
    }

    private String text(int position) {
        byte[] name = new byte[4];
        in.get(position, name);
        return new String(name, StandardCharsets.ISO_8859_1);
    }
}
