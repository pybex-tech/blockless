package com.dailyupdates.media.application;

import java.time.Duration;
import java.util.Optional;

import com.dailyupdates.media.domain.FileType;

/** Where the files themselves are kept. */
public interface Storage {

    /** A link that accepts one file of exactly this type and size. */
    String uploadLink(String key, FileType type, long sizeBytes, Duration validFor);

    /** Shows images in the app, and offers other files as a download. */
    String downloadLink(String key, FileType type, String name, Duration validFor);

    /** Empty if nothing was uploaded, or it is larger than allowed. */
    Optional<byte[]> read(String key, long maxBytes);

    void save(String key, FileType type, byte[] content);

    /** Does nothing if there is no such file. */
    void delete(String key);
}
