package com.dailyupdates.media.infrastructure;

import java.io.DataInputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Speaks just enough of ClamAV's protocol to check what is sent. Set TEST_CLAMAV_PORT to use a real one as well. */
class ClamAvScannerTest {

    private static final byte[] EICAR =
            "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*".getBytes(StandardCharsets.US_ASCII);

    @Test
    void sendsTheWholeFileAndUnderstandsTheAnswer() throws Exception {
        assertThat(scan("stream: OK\0", 200_000)).isTrue();
        assertThat(scan("stream: Win.Test.EICAR_HDB-1 FOUND\0", 10)).isFalse();
        assertThatThrownBy(() -> scan("INSTREAM size limit exceeded. ERROR\0", 10)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> scan("", 10)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void failsWhenNothingAnswers() {
        assertThatThrownBy(() -> new ClamAvScanner("localhost", 1).isClean(new byte[1])).isInstanceOf(java.io.UncheckedIOException.class);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "TEST_CLAMAV_PORT", matches = "\\d+")
    void worksWithARealClamAv() {
        var scanner = new ClamAvScanner("localhost", Integer.parseInt(System.getenv("TEST_CLAMAV_PORT")));
        assertThat(scanner.isClean(new byte[10 * 1024 * 1024])).isTrue();
        assertThat(scanner.isClean(EICAR)).isFalse();
    }

    private static boolean scan(String answer, int size) throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            var received = CompletableFuture.supplyAsync(() -> {
                try (var socket = server.accept()) {
                    var in = new DataInputStream(socket.getInputStream());
                    assertThat(new String(in.readNBytes(10), StandardCharsets.US_ASCII)).isEqualTo("zINSTREAM\0");
                    int total = 0;
                    for (int length = in.readInt(); length != 0; length = in.readInt()) {
                        total += in.readNBytes(length).length;
                    }
                    socket.getOutputStream().write(answer.getBytes(StandardCharsets.US_ASCII));
                    return total;
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            boolean clean = new ClamAvScanner("127.0.0.1", server.getLocalPort()).isClean(new byte[size]);
            assertThat(received.get()).isEqualTo(size);
            return clean;
        }
    }
}
