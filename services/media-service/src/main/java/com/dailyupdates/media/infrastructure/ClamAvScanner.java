package com.dailyupdates.media.infrastructure;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import com.dailyupdates.media.application.VirusScanner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

/** Sends files to ClamAV over the network, using its INSTREAM command. */
@Component
@ConditionalOnProperty(name = "app.scanner.provider", havingValue = "clamav")
class ClamAvScanner implements VirusScanner {

    private static final Logger log = LoggerFactory.getLogger(ClamAvScanner.class);
    private static final int CHUNK = 64 * 1024;

    private final String host;
    private final int port;

    ClamAvScanner(@Value("${app.scanner.host}") String host, @Value("${app.scanner.port}") int port) {
        Assert.hasText(host, "Set CLAMAV_HOST");
        this.host = host;
        this.port = port;
    }

    @Override
    public boolean isClean(byte[] content) {
        String answer = scan(content);
        if (answer.endsWith(" FOUND")) {
            log.warn("ClamAV refused a file: {}", answer);
            return false;
        }
        if (!answer.endsWith(" OK")) {
            throw new IllegalStateException("ClamAV could not scan a file: " + answer);
        }
        return true;
    }

    private String scan(byte[] content) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 1000);
            socket.setSoTimeout(5000);
            var out = new DataOutputStream(socket.getOutputStream());
            out.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            for (int start = 0; start < content.length; start += CHUNK) {
                int length = Math.min(CHUNK, content.length - start);
                out.writeInt(length);
                out.write(content, start, length);
            }
            out.writeInt(0); // the end
            out.flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\0", "").strip();
        } catch (IOException e) {
            throw new UncheckedIOException("ClamAV is not answering", e);
        }
    }
}
