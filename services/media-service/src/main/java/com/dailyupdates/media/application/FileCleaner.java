package com.dailyupdates.media.application;

import com.dailyupdates.media.domain.FileType;

/**
 * Checks that a file is what it claims to be, and removes hidden details from photos, such as where they were taken.
 * The picture itself is copied as it is: nothing is decoded, so quality stays the same and huge images can't fill memory.
 */
final class FileCleaner {

    static class UnreadableFileException extends RuntimeException {
        UnreadableFileException(String message) {
            super(message);
        }
    }

    private FileCleaner() {
    }

    static byte[] clean(FileType type, byte[] content) {
        try {
            return switch (type) {
                case JPEG -> JpegCleaner.clean(content);
                case PNG -> PngCleaner.clean(content);
                case HEIC -> HeicCleaner.clean(content);
                case PDF -> requirePdf(content);
            };
        } catch (IndexOutOfBoundsException | java.nio.BufferUnderflowException | IllegalArgumentException e) {
            throw new UnreadableFileException("It ends too early or has a wrong length inside");
        }
    }

    private static byte[] requirePdf(byte[] content) {
        if (!startsWith(content, 0, "%PDF-")) {
            throw new UnreadableFileException("It doesn't start like a PDF");
        }
        return content;
    }

    static boolean startsWith(byte[] content, int position, String text) {
        if (position + text.length() > content.length) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (content[position + i] != (byte) text.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}
