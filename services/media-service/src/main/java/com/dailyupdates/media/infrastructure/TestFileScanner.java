package com.dailyupdates.media.infrastructure;

import java.nio.charset.StandardCharsets;

import com.dailyupdates.media.application.VirusScanner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Finds only EICAR, the harmless file made for testing scanners. Exists only in the local profile. */
@Component
@Profile("local")
@ConditionalOnProperty(name = "app.scanner.provider", havingValue = "test-file-only")
class TestFileScanner implements VirusScanner {

    @Override
    public boolean isClean(byte[] content) {
        return !new String(content, StandardCharsets.ISO_8859_1).contains("EICAR-STANDARD-ANTIVIRUS-TEST-FILE");
    }
}
