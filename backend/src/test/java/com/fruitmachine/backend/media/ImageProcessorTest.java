package com.fruitmachine.backend.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.config.properties.BusinessProperties;
import com.fruitmachine.backend.media.service.ImageProcessor;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** Issue #80: the shared image pipeline (type by content, limits, orientation, metadata removal, resize, thumbnail, hash). */
class ImageProcessorTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
    private final ImageProcessor processor = new ImageProcessor(new BusinessCalendar(clock, new BusinessProperties("Asia/Ho_Chi_Minh")), clock);

    @Test
    void theContentDecidesTheTypeNotTheName() {
        var png = processor.process(MediaFixtures.image("png", 30, 20));
        assertThat(png.contentType()).isEqualTo("image/png");
        assertThat(png.extension()).isEqualTo("png");
        var jpeg = processor.process(MediaFixtures.image("jpg", 30, 20));
        assertThat(jpeg.contentType()).isEqualTo("image/jpeg");
        assertThat(jpeg.extension()).isEqualTo("jpg");
    }

    @Test
    void anythingElseIsRejected() {
        assertThatThrownBy(() -> processor.process("this is not an image".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("JPEG or PNG");
        assertThatThrownBy(() -> processor.process(new byte[0])).isInstanceOf(BadRequestException.class);
        byte[] gif = "GIF89a\u0001\u0000\u0001\u0000".getBytes(StandardCharsets.ISO_8859_1);
        assertThatThrownBy(() -> processor.process(gif)).isInstanceOf(BadRequestException.class);
        // Right magic bytes, broken body.
        byte[] truncated = java.util.Arrays.copyOf(MediaFixtures.image("png", 50, 50), 40);
        assertThatThrownBy(() -> processor.process(truncated)).isInstanceOf(BadRequestException.class).hasMessageContaining("could not be read");
    }

    @Test
    void sizeAndPixelLimitsAreCheckedBeforeDecoding() {
        byte[] big = new byte[ImageProcessor.MAX_INPUT_BYTES + 1];
        System.arraycopy(MediaFixtures.image("png", 10, 10), 0, big, 0, 8);
        assertThatThrownBy(() -> processor.process(big)).isInstanceOf(BadRequestException.class).hasMessageContaining("10 MB");
        assertThatThrownBy(() -> processor.process(MediaFixtures.image("png", 100, 100), 10)).hasMessageContaining("larger than");
        // Issue #147: the code and the limit.
        assertThatThrownBy(() -> processor.process(MediaFixtures.image("png", 100, 100), 10)).isInstanceOfSatisfying(BadRequestException.class, ex -> {
            org.assertj.core.api.Assertions.assertThat(ex.explicitCode()).isEqualTo(com.fruitmachine.backend.common.error.ErrorCode.IMAGE_TOO_LARGE);
            org.assertj.core.api.Assertions.assertThat(ex.params()).containsEntry("maxBytes", 10);
        });
        assertThatThrownBy(() -> processor.process("this is not an image".getBytes(StandardCharsets.UTF_8))).isInstanceOfSatisfying(BadRequestException.class,
                ex -> org.assertj.core.api.Assertions.assertThat(ex.explicitCode()).isEqualTo(com.fruitmachine.backend.common.error.ErrorCode.IMAGE_TYPE_UNSUPPORTED));
        // 30 megapixels compresses to a few kB but must not be decoded.
        byte[] thirtyMp = MediaFixtures.write(new BufferedImage(6000, 5000, BufferedImage.TYPE_BYTE_BINARY), "png");
        assertThat(thirtyMp.length).isLessThan(ImageProcessor.MAX_INPUT_BYTES);
        assertThatThrownBy(() -> processor.process(thirtyMp)).isInstanceOf(BadRequestException.class).hasMessageContaining("25 megapixels");
        assertThatThrownBy(() -> processor.process(thirtyMp)).isInstanceOfSatisfying(BadRequestException.class, ex -> {
            org.assertj.core.api.Assertions.assertThat(ex.explicitCode()).isEqualTo(com.fruitmachine.backend.common.error.ErrorCode.IMAGE_TOO_MANY_PIXELS);
            org.assertj.core.api.Assertions.assertThat(ex.params()).containsEntry("maxPixels", 25_000_000L);
        });
    }

    @Test
    void largeImagesAreResizedWithAThumbnailAndSmallOnesAreNotEnlarged() throws IOException {
        var large = processor.process(MediaFixtures.image("png", 3200, 1600));
        assertThat(large.width()).isEqualTo(1600);
        assertThat(large.height()).isEqualTo(800);
        assertThat(read(large.data()).getWidth()).isEqualTo(1600);
        BufferedImage thumbnail = read(large.thumbnail());
        assertThat(thumbnail.getWidth()).isEqualTo(400);
        assertThat(thumbnail.getHeight()).isEqualTo(200);

        var tall = processor.process(MediaFixtures.image("jpg", 900, 2700));
        assertThat(tall.height()).isEqualTo(1600);
        assertThat(tall.width()).isEqualTo(533);
        assertThat(read(tall.thumbnail()).getHeight()).isEqualTo(400);

        var small = processor.process(MediaFixtures.image("png", 120, 80));
        assertThat(small.width()).isEqualTo(120);
        assertThat(read(small.thumbnail()).getWidth()).isEqualTo(120);

        var line = processor.process(MediaFixtures.image("png", 4001, 1));
        assertThat(line.width()).isEqualTo(1600);
        assertThat(line.height()).isEqualTo(1);
    }

    @Test
    void exifOrientationIsAppliedAndEveryMetadataBlockIsDropped() throws IOException {
        byte[] camera = MediaFixtures.withExif(MediaFixtures.leftRedRightBlue("jpg", 80, 40), 6, "2026:11:30 08:15:00", "+07:00");
        assertThat(new String(camera, StandardCharsets.ISO_8859_1)).contains("Exif", MediaFixtures.SECRET_TEXT);

        var result = processor.process(camera);
        // Orientation 6 = rotate 90 degrees clockwise: the left (red) half ends up on top.
        assertThat(result.width()).isEqualTo(40);
        assertThat(result.height()).isEqualTo(80);
        BufferedImage upright = read(result.data());
        assertThat(isRed(upright.getRGB(20, 10))).isTrue();
        assertThat(isBlue(upright.getRGB(20, 70))).isTrue();
        for (byte[] stored : new byte[][] {result.data(), result.thumbnail()}) {
            assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("Exif", MediaFixtures.SECRET_TEXT);
        }
        assertThat(result.capturedAt()).isEqualTo(Instant.parse("2026-11-30T01:15:00Z"));
    }

    @Test
    void everyOrientationMapsTheLeftHalf() throws IOException {
        // Where the red (left) half of an 80 x 40 source ends up after applying each EXIF orientation.
        assertRed(1, 80, 40, 10, 20);
        assertRed(2, 80, 40, 70, 20);
        assertRed(3, 80, 40, 70, 20);
        assertRed(4, 80, 40, 10, 20);
        assertRed(5, 40, 80, 20, 10);
        assertRed(6, 40, 80, 20, 10);
        assertRed(7, 40, 80, 20, 70);
        assertRed(8, 40, 80, 20, 70);
    }

    @Test
    void capturedAtWithoutOffsetUsesTheBusinessZoneAndImplausibleTimesAreIgnored() {
        byte[] local = MediaFixtures.withExif(MediaFixtures.image("jpg", 20, 20), 1, "2026:11:30 08:15:00", null);
        assertThat(processor.process(local).capturedAt()).isEqualTo(Instant.parse("2026-11-30T01:15:00Z"));
        byte[] future = MediaFixtures.withExif(MediaFixtures.image("jpg", 20, 20), 1, "2030:01:01 00:00:00", "+07:00");
        assertThat(processor.process(future).capturedAt()).isNull();
        byte[] garbage = MediaFixtures.withExif(MediaFixtures.image("jpg", 20, 20), 9, "not a date at all!!", "zz");
        var result = processor.process(garbage);
        assertThat(result.capturedAt()).isNull();
        assertThat(result.width()).isEqualTo(20);
        assertThat(processor.process(MediaFixtures.image("jpg", 20, 20)).capturedAt()).isNull();
    }

    @Test
    void theHashIsTheSha256OfTheStoredBytes() throws Exception {
        var result = processor.process(MediaFixtures.image("png", 64, 64));
        assertThat(result.sha256()).matches("^[0-9a-f]{64}$")
                .isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(result.data())));
    }

    @Test
    void pngTransparencyIsKept() throws IOException {
        var image = new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB);
        var result = processor.process(MediaFixtures.write(image, "png"));
        assertThat(result.contentType()).isEqualTo("image/png");
        assertThat(read(result.data()).getColorModel().hasAlpha()).isTrue();
    }

    private void assertRed(int orientation, int width, int height, int x, int y) throws IOException {
        byte[] jpeg = MediaFixtures.withExif(MediaFixtures.leftRedRightBlue("jpg", 80, 40), orientation, null, null);
        var result = processor.process(jpeg);
        assertThat(result.width()).as("width, orientation %d", orientation).isEqualTo(width);
        assertThat(result.height()).as("height, orientation %d", orientation).isEqualTo(height);
        assertThat(isRed(read(result.data()).getRGB(x, y))).as("red at %d,%d, orientation %d", x, y, orientation).isTrue();
    }

    private static boolean isRed(int rgb) {
        var c = new Color(rgb);
        return c.getRed() > 180 && c.getBlue() < 90;
    }

    private static boolean isBlue(int rgb) {
        var c = new Color(rgb);
        return c.getBlue() > 180 && c.getRed() < 90;
    }

    private static BufferedImage read(byte[] data) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(data));
    }
}
