package com.fruitmachine.backend.media.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Minimal, bounds-checked reader of the two EXIF values the pipeline needs from a JPEG (APP1 "Exif"): Orientation (0x0112, IFD0) and
 * DateTimeOriginal (0x9003) with OffsetTimeOriginal (0x9011) from the Exif sub-IFD. Anything malformed yields the defaults; the bytes are
 * only read, never trusted for offsets outside the segment.
 */
final class ExifReader {
    private static final int TAG_ORIENTATION = 0x0112;
    private static final int TAG_EXIF_IFD = 0x8769;
    private static final int TAG_DATE_TIME_ORIGINAL = 0x9003;
    private static final int TAG_OFFSET_TIME_ORIGINAL = 0x9011;
    private static final DateTimeFormatter EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss");

    record Exif(int orientation, LocalDateTime dateTimeOriginal, ZoneOffset offset) {
        static final Exif NONE = new Exif(1, null, null);
    }

    private ExifReader() {
    }

    static Exif read(byte[] jpeg) {
        try {
            int i = 2;
            while (i + 4 <= jpeg.length) {
                if ((jpeg[i] & 0xFF) != 0xFF) return Exif.NONE;
                int marker = jpeg[i + 1] & 0xFF;
                if (marker == 0xFF) {
                    i++;
                    continue;
                }
                if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
                    i += 2;
                    continue;
                }
                if (marker == 0xDA || marker == 0xD9) return Exif.NONE;
                int length = u16(jpeg, i + 2, false);
                if (length < 2 || i + 2 + length > jpeg.length) return Exif.NONE;
                if (marker == 0xE1 && length >= 16 && isExifHeader(jpeg, i + 4)) {
                    return tiff(jpeg, i + 10, length - 8);
                }
                i += 2 + length;
            }
        } catch (RuntimeException ignored) {
            // Malformed metadata never rejects an image: it is dropped by the re-encode anyway.
        }
        return Exif.NONE;
    }

    private static boolean isExifHeader(byte[] b, int at) {
        return b[at] == 'E' && b[at + 1] == 'x' && b[at + 2] == 'i' && b[at + 3] == 'f' && b[at + 4] == 0 && b[at + 5] == 0;
    }

    private static Exif tiff(byte[] b, int start, int length) {
        Tiff t = new Tiff(b, start, length);
        boolean little;
        if (t.byteAt(0) == 'I' && t.byteAt(1) == 'I') little = true;
        else if (t.byteAt(0) == 'M' && t.byteAt(1) == 'M') little = false;
        else return Exif.NONE;
        t.little = little;
        if (t.u16(2) != 42) return Exif.NONE;
        int orientation = 1;
        long exifIfd = -1;
        int ifd0 = (int) t.u32(4);
        int count = t.u16(ifd0);
        for (int n = 0; n < count && n < 512; n++) {
            int entry = ifd0 + 2 + n * 12;
            int tag = t.u16(entry);
            if (tag == TAG_ORIENTATION) {
                int value = t.u16(entry + 8);
                if (value >= 1 && value <= 8) orientation = value;
            } else if (tag == TAG_EXIF_IFD) {
                exifIfd = t.u32(entry + 8);
            }
        }
        LocalDateTime taken = null;
        ZoneOffset offset = null;
        if (exifIfd > 0 && exifIfd < length) {
            int ifd = (int) exifIfd;
            int entries = t.u16(ifd);
            for (int n = 0; n < entries && n < 512; n++) {
                int entry = ifd + 2 + n * 12;
                int tag = t.u16(entry);
                if (tag == TAG_DATE_TIME_ORIGINAL) taken = parseTime(t.ascii(entry));
                else if (tag == TAG_OFFSET_TIME_ORIGINAL) offset = parseOffset(t.ascii(entry));
            }
        }
        return new Exif(orientation, taken, offset);
    }

    private static LocalDateTime parseTime(String value) {
        if (value == null || value.length() < 19) return null;
        try {
            return LocalDateTime.parse(value.substring(0, 19), EXIF_TIME);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static ZoneOffset parseOffset(String value) {
        if (value == null || value.length() < 6) return null;
        try {
            return ZoneOffset.of(value.substring(0, 6));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static int u16(byte[] b, int at, boolean little) {
        int x = b[at] & 0xFF, y = b[at + 1] & 0xFF;
        return little ? (y << 8) | x : (x << 8) | y;
    }

    /** A view of the TIFF block: every offset is relative to its start and checked against its length. */
    private static final class Tiff {
        private final byte[] b;
        private final int start;
        private final int length;
        private boolean little;

        Tiff(byte[] b, int start, int length) {
            this.b = b;
            this.start = start;
            this.length = Math.min(length, b.length - start);
        }

        int byteAt(int offset) {
            check(offset, 1);
            return b[start + offset];
        }

        int u16(int offset) {
            check(offset, 2);
            return ExifReader.u16(b, start + offset, little);
        }

        long u32(int offset) {
            check(offset, 4);
            int at = start + offset;
            long x0 = b[at] & 0xFF, x1 = b[at + 1] & 0xFF, x2 = b[at + 2] & 0xFF, x3 = b[at + 3] & 0xFF;
            return little ? (x3 << 24) | (x2 << 16) | (x1 << 8) | x0 : (x0 << 24) | (x1 << 16) | (x2 << 8) | x3;
        }

        /** ASCII value of an IFD entry (type 2): inline when it fits in 4 bytes, otherwise at the offset. */
        String ascii(int entry) {
            if (u16(entry + 2) != 2) return null;
            long count = u32(entry + 4);
            if (count <= 0 || count > 64) return null;
            int at = count <= 4 ? entry + 8 : (int) u32(entry + 8);
            check(at, (int) count);
            var text = new StringBuilder();
            for (int k = 0; k < count; k++) {
                int c = b[start + at + k] & 0xFF;
                if (c == 0) break;
                text.append((char) c);
            }
            return text.toString();
        }

        private void check(int offset, int size) {
            if (offset < 0 || size < 0 || offset + size > length) throw new IndexOutOfBoundsException();
        }
    }
}
