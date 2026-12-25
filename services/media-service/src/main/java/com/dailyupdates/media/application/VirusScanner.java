package com.dailyupdates.media.application;

public interface VirusScanner {

    /** Throws if the scanner can't answer, so a file is never let through unchecked. */
    boolean isClean(byte[] content);
}
