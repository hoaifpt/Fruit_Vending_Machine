package com.fruitmachine.backend.media.service;

import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.HexFormat;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.stereotype.Component;

/**
 * Issue #80: the one validation pipeline of every uploaded image. The content decides the type (JPEG or PNG magic bytes; declared type
 * and file name are ignored); the size and the pixel count are checked before decoding; the EXIF orientation is applied and
 * DateTimeOriginal kept as {@code capturedAt}; the image is resized (longest side 1600 px, thumbnail 400 px) and re-encoded (JPEG
 * quality 0.85, PNG stays PNG), which drops every metadata block (EXIF including GPS, comments, ICC profiles, text chunks).
 */
@Component
public class ImageProcessor {
    public static final int MAX_INPUT_BYTES = 10 * 1024 * 1024;
    public static final long MAX_PIXELS = 25_000_000L;
    public static final int MAX_SIDE = 1600;
    public static final int THUMBNAIL_SIDE = 400;
    public static final int MAX_STORED_BYTES = 5 * 1024 * 1024;
    /** Issue #147: params of IMAGE_TYPE_UNSUPPORTED. */
    public static final Map<String, Object> ALLOWED = Map.of("allowed", List.of("image/jpeg", "image/png"));
    static final float JPEG_QUALITY = 0.85f;
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    /** A processed image ready to upload: {@code data} and {@code thumbnail} carry no metadata. */
    public record ProcessedImage(String contentType, String extension, byte[] data, int width, int height, String sha256, byte[] thumbnail,
            Instant capturedAt) {
    }

    private final BusinessCalendar calendar;
    private final Clock clock;

    public ImageProcessor(BusinessCalendar calendar, Clock clock) {
        this.calendar = calendar;
        this.clock = clock;
    }

    public ProcessedImage process(byte[] input) {
        return process(input, MAX_INPUT_BYTES);
    }

    /** @param maxInputBytes a caller limit below {@link #MAX_INPUT_BYTES} (public report photos keep 2 MB) */
    public ProcessedImage process(byte[] input, int maxInputBytes) {
        int limit = Math.min(maxInputBytes, MAX_INPUT_BYTES);
        if (input == null || input.length == 0) throw invalid("the image is empty", com.fruitmachine.backend.common.error.ErrorCode.REQUIRED, Map.of());
        if (input.length > limit) throw invalid("the image is larger than " + megabytes(limit), com.fruitmachine.backend.common.error.ErrorCode.IMAGE_TOO_LARGE, Map.of("maxBytes", limit));
        boolean jpeg = startsWith(input, JPEG);
        if (!jpeg && !startsWith(input, PNG)) throw invalid("images must be JPEG or PNG", com.fruitmachine.backend.common.error.ErrorCode.IMAGE_TYPE_UNSUPPORTED, ALLOWED);
        ExifReader.Exif exif = jpeg ? ExifReader.read(input) : ExifReader.Exif.NONE;
        BufferedImage decoded = decode(input, jpeg ? "jpeg" : "png");
        BufferedImage upright = orient(decoded, exif.orientation(), jpeg);
        BufferedImage main = scale(upright, MAX_SIDE);
        byte[] data = encode(main, jpeg);
        if (data.length > MAX_STORED_BYTES) throw invalid("the image is larger than 5 MB after processing", com.fruitmachine.backend.common.error.ErrorCode.IMAGE_TOO_LARGE, Map.of("maxBytes", MAX_STORED_BYTES));
        byte[] thumbnail = encode(scale(upright, THUMBNAIL_SIDE), jpeg);
        return new ProcessedImage(jpeg ? "image/jpeg" : "image/png", jpeg ? "jpg" : "png", data, main.getWidth(), main.getHeight(), sha256(data),
                thumbnail, capturedAt(exif));
    }

    private Instant capturedAt(ExifReader.Exif exif) {
        if (exif.dateTimeOriginal() == null) return null;
        Instant at = exif.offset() != null ? exif.dateTimeOriginal().toInstant(exif.offset())
                : exif.dateTimeOriginal().atZone(calendar.zone()).toInstant();
        // Informational only: a camera clock in the future or before digital cameras is ignored.
        if (at.isAfter(clock.instant().plus(Duration.ofDays(1))) || at.isBefore(Instant.parse("1990-01-01T00:00:00Z"))) return null;
        return at;
    }

    private static BufferedImage decode(byte[] input, String format) {
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(input))) {
            var readers = ImageIO.getImageReadersByFormatName(format);
            if (stream == null || !readers.hasNext()) throw invalid("the image could not be read");
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                long width = reader.getWidth(0), height = reader.getHeight(0);
                if (width <= 0 || height <= 0) throw invalid("the image could not be read");
                if (width * height > MAX_PIXELS) throw invalid("images must be at most 25 megapixels", com.fruitmachine.backend.common.error.ErrorCode.IMAGE_TOO_MANY_PIXELS, Map.of("maxPixels", MAX_PIXELS));
                BufferedImage image = reader.read(0);
                if (image == null) throw invalid("the image could not be read");
                return image;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException ex) {
            if (ex instanceof BadRequestException bad) throw bad;
            throw invalid("the image could not be read");
        }
    }

    /** Draws the pixels upright on a plain RGB (or ARGB for PNG with alpha) canvas; JPEG has no alpha and gets a white background. */
    static BufferedImage orient(BufferedImage source, int orientation, boolean jpeg) {
        int w = source.getWidth(), h = source.getHeight();
        boolean swap = orientation >= 5 && orientation <= 8;
        AffineTransform t = switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
            default -> new AffineTransform();
        };
        boolean alpha = !jpeg && source.getColorModel().hasAlpha();
        var target = new BufferedImage(swap ? h : w, swap ? w : h, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = target.createGraphics();
        try {
            if (!alpha) {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, target.getWidth(), target.getHeight());
            }
            g.drawImage(source, t, null);
        } finally {
            g.dispose();
        }
        return target;
    }

    /** Longest side at most {@code side}; never enlarges. Halves first so large reductions stay smooth. */
    static BufferedImage scale(BufferedImage image, int side) {
        int longest = Math.max(image.getWidth(), image.getHeight());
        if (longest <= side) return image;
        double factor = (double) side / longest;
        int targetW = Math.max(1, (int) Math.round(image.getWidth() * factor));
        int targetH = Math.max(1, (int) Math.round(image.getHeight() * factor));
        BufferedImage current = image;
        while (current.getWidth() / 2 >= targetW && current.getHeight() / 2 >= targetH) {
            current = resize(current, current.getWidth() / 2, current.getHeight() / 2);
        }
        return current.getWidth() == targetW && current.getHeight() == targetH ? current : resize(current, targetW, targetH);
    }

    private static BufferedImage resize(BufferedImage image, int width, int height) {
        var target = new BufferedImage(width, height, image.getType() == BufferedImage.TYPE_INT_ARGB ? BufferedImage.TYPE_INT_ARGB
                : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = target.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(image, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return target;
    }

    private static byte[] encode(BufferedImage image, boolean jpeg) {
        try (var out = new ByteArrayOutputStream()) {
            if (jpeg) {
                ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
                try (var stream = new MemoryCacheImageOutputStream(out)) {
                    writer.setOutput(stream);
                    ImageWriteParam param = writer.getDefaultWriteParam();
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(JPEG_QUALITY);
                    writer.write(null, new IIOImage(image, null, null), param);
                } finally {
                    writer.dispose();
                }
            } else if (!ImageIO.write(image, "png", out)) {
                throw invalid("the image could not be processed");
            }
            return out.toByteArray();
        } catch (IOException ex) {
            throw invalid("the image could not be processed");
        }
    }

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        return data.length >= prefix.length && Arrays.equals(Arrays.copyOf(data, prefix.length), prefix);
    }

    private static String megabytes(int bytes) {
        return (bytes / (1024 * 1024)) + " MB";
    }

    private static BadRequestException invalid(String message) {
        return invalid(message, com.fruitmachine.backend.common.error.ErrorCode.IMAGE_TYPE_UNSUPPORTED, ALLOWED);
    }

    /** Issue #147: the rule's code and its limit. */
    private static BadRequestException invalid(String message, com.fruitmachine.backend.common.error.ErrorCode code, Map<String, ?> params) {
        return new BadRequestException(code, params, message);
    }
}
