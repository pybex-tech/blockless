package com.dailyupdates.media.application;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.ImageIO;

import com.dailyupdates.media.application.FileCleaner.UnreadableFileException;
import com.dailyupdates.media.domain.FileType;
import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.GpsDirectory;
import com.drew.metadata.xmp.XmpDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The photos were made by macOS, with GPS details, a camera name and a note added. A separate library checks the result. */
class FileCleanerTest {

    @ParameterizedTest
    @CsvSource({"photo.jpg, JPEG", "photo.png, PNG", "photo.heic, HEIC", "photo-xmp.heic, HEIC"})
    void removesHiddenDetails(String name, FileType type) throws Exception {
        byte[] original = photo(name);
        assertThat(text(original)).contains("SECRET");
        assertThat(hasLocation(original)).isTrue();

        byte[] cleaned = FileCleaner.clean(type, original);
        assertThat(text(cleaned)).doesNotContain("SECRET");
        assertThat(hasLocation(cleaned)).isFalse();
        assertThat(FileCleaner.clean(type, cleaned)).isEqualTo(cleaned); // and it is still a proper file
    }

    @ParameterizedTest
    @CsvSource({"photo.jpg, JPEG", "photo.png, PNG"})
    void keepsThePictureExactly(String name, FileType type) throws Exception {
        assertThat(pixels(FileCleaner.clean(type, photo(name)))).isEqualTo(pixels(photo(name)));
    }

    @Test
    void keepsJpegsTheRightWayUp() throws Exception {
        assertThat(read(photo("photo.jpg")).getFirstDirectoryOfType(ExifIFD0Directory.class).getInt(ExifIFD0Directory.TAG_ORIENTATION)).isEqualTo(6);
        Metadata cleaned = read(FileCleaner.clean(FileType.JPEG, photo("photo.jpg")));
        assertThat(cleaned.getFirstDirectoryOfType(ExifIFD0Directory.class).getInt(ExifIFD0Directory.TAG_ORIENTATION)).isEqualTo(6);
        assertThat(cleaned.getFirstDirectoryOfType(ExifIFD0Directory.class).getTagCount()).isEqualTo(1);
    }

    @Test
    void dropsWhatPhonesAddAfterThePicture() throws IOException {
        byte[] jpeg = photo("photo.jpg");
        assertThat(FileCleaner.clean(FileType.JPEG, join(jpeg, photo("photo.jpg")))).isEqualTo(FileCleaner.clean(FileType.JPEG, jpeg));

        byte[] video = "SECRETVIDEO".getBytes();
        byte[] box = ByteBuffer.allocate(8 + video.length).putInt(8 + video.length).put("mpvd".getBytes()).put(video).array();
        byte[] cleaned = FileCleaner.clean(FileType.HEIC, join(photo("photo.heic"), box));
        assertThat(text(cleaned)).doesNotContain("SECRET", "mpvd");
    }

    @Test
    void refusesFilesThatAreSomethingElse() throws IOException {
        byte[] page = "<html><script>alert(1)</script>".getBytes();
        for (FileType type : FileType.values()) {
            assertThatThrownBy(() -> FileCleaner.clean(type, page)).isInstanceOf(UnreadableFileException.class);
            assertThatThrownBy(() -> FileCleaner.clean(type, new byte[0])).isInstanceOf(UnreadableFileException.class);
        }
        byte[] png = photo("photo.png");
        assertThatThrownBy(() -> FileCleaner.clean(FileType.JPEG, png)).isInstanceOf(UnreadableFileException.class);
        assertThat(FileCleaner.clean(FileType.PDF, "%PDF-1.7 ...".getBytes())).isNotEmpty();
    }

    /** Damaged files must be refused or cleaned. They must never cause any other error. */
    @ParameterizedTest
    @CsvSource({"photo.jpg, JPEG", "photo.png, PNG", "photo.heic, HEIC", "photo-xmp.heic, HEIC"})
    void copesWithDamagedFiles(String name, FileType type) throws IOException {
        byte[] original = photo(name);
        for (int length = 0; length < original.length; length++) {
            cleanOrRefuse(type, Arrays.copyOf(original, length));
        }
        var random = new Random(7);
        for (int i = 0; i < 20_000; i++) {
            byte[] damaged = original.clone();
            for (int change = 0; change <= random.nextInt(4); change++) {
                damaged[random.nextInt(damaged.length)] = (byte) random.nextInt(256);
            }
            cleanOrRefuse(type, damaged);
        }
    }

    private static void cleanOrRefuse(FileType type, byte[] content) {
        try {
            FileCleaner.clean(type, content);
        } catch (UnreadableFileException expected) {
            // fine
        }
    }

    private static byte[] photo(String name) throws IOException {
        try (var in = FileCleanerTest.class.getResourceAsStream("/" + name)) {
            return in.readAllBytes();
        }
    }

    private static boolean hasLocation(byte[] content) throws Exception {
        Metadata metadata = read(content);
        return metadata.getDirectoriesOfType(GpsDirectory.class).stream().anyMatch(gps -> gps.getTagCount() > 0)
                || metadata.getDirectoriesOfType(XmpDirectory.class).stream().anyMatch(xmp -> xmp.getXmpProperties().toString().contains("GPS"))
                || text(content).contains("GPSLatitude");
    }

    private static Metadata read(byte[] content) throws Exception {
        return ImageMetadataReader.readMetadata(new ByteArrayInputStream(content));
    }

    private static String text(byte[] content) {
        return new String(content, StandardCharsets.ISO_8859_1);
    }

    private static int[] pixels(byte[] content) throws IOException {
        var image = ImageIO.read(new ByteArrayInputStream(content));
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }

    private static byte[] join(byte[] first, byte[] second) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(first);
        out.writeBytes(second);
        return out.toByteArray();
    }
}
