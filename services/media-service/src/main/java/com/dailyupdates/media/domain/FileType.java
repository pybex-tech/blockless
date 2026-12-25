package com.dailyupdates.media.domain;

import java.util.Arrays;
import java.util.Optional;

public enum FileType {
    JPEG("image/jpeg"), PNG("image/png"), HEIC("image/heic"), PDF("application/pdf");

    private final String contentType;

    FileType(String contentType) {
        this.contentType = contentType;
    }

    public String contentType() {
        return contentType;
    }

    public static Optional<FileType> of(String contentType) {
        return Arrays.stream(values()).filter(type -> type.contentType.equalsIgnoreCase(contentType)).findFirst();
    }
}
