package com.fruitmachine.backend.media;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;

/** Issue #80 test images: plain JPEG / PNG, two-colour images for orientation checks, and JPEGs with an EXIF block. */
public final class MediaFixtures {
    public static final String SECRET_TEXT = "GPS-SECRET-LOCATION";

    private MediaFixtures() {
    }

    public static byte[] image(String format, int width, int height) {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(new Color(40, 160, 60));
        g.fillRect(0, 0, width, height);
        g.dispose();
        return write(image, format);
    }

    /** Left half red, right half blue. */
    public static byte[] leftRedRightBlue(String format, int width, int height) {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, width / 2, height);
        g.setColor(Color.BLUE);
        g.fillRect(width / 2, 0, width - width / 2, height);
        g.dispose();
        return write(image, format);
    }

    public static byte[] write(BufferedImage image, String format) {
        try (var out = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, format, out)) throw new IllegalStateException("no writer for " + format);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * Inserts an APP1 EXIF block (big-endian TIFF) right after SOI: IFD0 with ImageDescription (a secret text standing in for GPS data),
     * Orientation and the Exif IFD pointer; the Exif IFD with DateTimeOriginal and OffsetTimeOriginal (either may be null).
     */
    public static byte[] withExif(byte[] jpeg, int orientation, String dateTimeOriginal, String offset) {
        var tiff = new ByteArrayOutputStream();
        byte[] description = (SECRET_TEXT + "\0").getBytes(StandardCharsets.US_ASCII);
        byte[] date = dateTimeOriginal == null ? null : (dateTimeOriginal + "\0").getBytes(StandardCharsets.US_ASCII);
        byte[] zone = offset == null ? null : (offset + "\0").getBytes(StandardCharsets.US_ASCII);
        int ifd0 = 8, ifd0Size = 2 + 3 * 12 + 4;
        int exifIfd = ifd0 + ifd0Size;
        int exifEntries = (date == null ? 0 : 1) + (zone == null ? 0 : 1);
        int dataStart = exifIfd + 2 + exifEntries * 12 + 4;
        int dateAt = dataStart, zoneAt = dateAt + (date == null ? 0 : date.length), descAt = zoneAt + (zone == null ? 0 : zone.length);
        tiff.writeBytes(new byte[] {'M', 'M', 0, 42});
        u32(tiff, ifd0);
        u16(tiff, 3);
        entry(tiff, 0x010E, 2, description.length, descAt);
        tiff.writeBytes(new byte[] {0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) orientation, 0, 0});
        entry(tiff, 0x8769, 4, 1, exifIfd);
        u32(tiff, 0);
        u16(tiff, exifEntries);
        if (date != null) entry(tiff, 0x9003, 2, date.length, dateAt);
        if (zone != null) entry(tiff, 0x9011, 2, zone.length, zoneAt);
        u32(tiff, 0);
        if (date != null) tiff.writeBytes(date);
        if (zone != null) tiff.writeBytes(zone);
        tiff.writeBytes(description);
        byte[] body = tiff.toByteArray();
        int length = 2 + 6 + body.length;
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xE1, (byte) (length >> 8), (byte) length, 'E', 'x', 'i', 'f', 0, 0});
        out.writeBytes(body);
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private static void entry(ByteArrayOutputStream out, int tag, int type, int count, int value) {
        u16(out, tag);
        u16(out, type);
        u32(out, count);
        u32(out, value);
    }

    private static void u16(ByteArrayOutputStream out, int value) {
        out.write(value >> 8);
        out.write(value);
    }

    private static void u32(ByteArrayOutputStream out, int value) {
        out.write(value >>> 24);
        out.write(value >>> 16);
        out.write(value >>> 8);
        out.write(value);
    }
}
