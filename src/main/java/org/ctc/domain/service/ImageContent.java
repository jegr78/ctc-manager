package org.ctc.domain.service;

import java.util.Locale;
import org.ctc.domain.exception.BusinessRuleException;

/** Recognises PNG, JPEG, WebP and AVIF files by their leading bytes and reads their pixel size without decoding them. */
public final class ImageContent {
    /** Every scan repaints the whole picture; ordinary progressive files have about ten. */
    public static final int MAX_JPEG_SCANS = 100;
    private static final int ISPE_BOX_BYTES = 20;

    private ImageContent() { }

    public enum Format {
        PNG, JPEG, WEBP, AVIF;

        /** The format a filename declares through its extension. */
        public static Format ofFilename(String filename) {
            String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".png")) return PNG;
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return JPEG;
            if (lower.endsWith(".webp")) return WEBP;
            if (lower.endsWith(".avif")) return AVIF;
            throw new IllegalArgumentException("Unsupported image file type: " + filename);
        }

        public boolean matches(byte[] data) {
            return switch (this) {
                case PNG -> startsWith(data, 0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A);
                case JPEG -> startsWith(data, 0, 0xFF, 0xD8, 0xFF);
                case WEBP -> startsWith(data, 0, 'R', 'I', 'F', 'F') && startsWith(data, 8, 'W', 'E', 'B', 'P');
                case AVIF -> isAvif(data);
            };
        }

        public String extension() {
            return switch (this) {
                case PNG -> ".png";
                case JPEG -> ".jpg";
                case WEBP -> ".webp";
                case AVIF -> ".avif";
            };
        }

        public String mediaType() {
            return switch (this) {
                case PNG -> "image/png";
                case JPEG -> "image/jpeg";
                case WEBP -> "image/webp";
                case AVIF -> "image/avif";
            };
        }
    }

    public record Dimensions(int width, int height) { }

    /** The format the leading bytes show, or null for anything else. */
    public static Format detect(byte[] data) {
        for (var format : Format.values()) if (format.matches(data)) return format;
        return null;
    }

    /** GIF is no {@link Format}, because only logos, thumbnails and attachments accept it. */
    public static boolean isGif(byte[] data) {
        return startsWith(data, 0, 'G', 'I', 'F', '8');
    }

    /** Whether the file is an AVIF image sequence or a WebP file that declares an animation. */
    public static boolean isAnimated(byte[] data) {
        if (isAvif(data)) return startsWith(data, 8, 'a', 'v', 'i', 's');
        return Format.WEBP.matches(data) && startsWith(data, 12, 'V', 'P', '8', 'X') && data.length > 20 && (data[20] & 0x02) != 0;
    }

    /** Whether the file is a PNG that declares animation frames, which must come before the image data. */
    public static boolean isAnimatedPng(byte[] data) {
        if (!Format.PNG.matches(data)) return false;
        long chunk = 8;
        while (chunk + 8 <= data.length) {
            int start = (int) chunk;
            if (startsWith(data, start + 4, 'a', 'c', 'T', 'L')) return true;
            if (startsWith(data, start + 4, 'I', 'D', 'A', 'T')) return false;
            chunk += 12 + Integer.toUnsignedLong(int32(data, start));
        }
        return false;
    }

    /** The number of scans a JPEG decoder would read, or 0 for other formats. */
    public static int jpegScans(byte[] data) {
        if (!Format.JPEG.matches(data)) return 0;
        int scans = 0;
        boolean frame = false;
        int position = 2;
        while (true) {
            // Decoders skip everything up to the next marker, so stray bytes must not hide one.
            while (position + 1 < data.length && !isMarker(data, position)) position++;
            if (position + 1 >= data.length) return scans;
            int marker = data[position + 1] & 0xFF;
            position += 2;
            // ImageIO skips a first image that holds only tables and decodes the next one.
            if (marker == 0xD9 && (frame || scans > 0)) return scans;
            if (marker == 0xDA) scans++;
            if (isJpegFrame(marker)) frame = true;
            // Decoders resynchronise at reserved markers instead of skipping a length.
            boolean standalone = marker < 0xC0 || marker >= 0xD0 && marker <= 0xD9;
            if (standalone) continue;
            if (position + 1 >= data.length) return scans;
            position += Math.max(2, uint16(data, position));
        }
    }

    /** 0xFF followed by 0x00 is a stuffed data byte, followed by 0xFF it is padding. */
    static boolean isMarker(byte[] data, int position) {
        return (data[position] & 0xFF) == 0xFF && data[position + 1] != 0 && (data[position + 1] & 0xFF) != 0xFF;
    }

    /** Rejects an image whose filename extension names another format than its content. */
    static void requireMatchingExtension(String filename, Format format) {
        Format declared;
        try {
            declared = Format.ofFilename(filename);
        } catch (IllegalArgumentException unsupported) {
            declared = null;
        }
        if (format != declared) {
            throw new BusinessRuleException(filename + " is " + (format == Format.AVIF ? "an " : "a ") + format
                    + " image; its file extension must be " + format.extension());
        }
    }

    /** The pixel size stored in the header; throws when the header is truncated or unknown. */
    public static Dimensions dimensions(byte[] data) {
        var format = detect(data);
        if (format == null) throw new IllegalArgumentException("Only PNG, JPEG, WebP and AVIF images are supported");
        var size = switch (format) {
            case PNG -> data.length >= 24 && startsWith(data, 12, 'I', 'H', 'D', 'R') ? new Dimensions(int32(data, 16), int32(data, 20)) : null;
            case JPEG -> jpeg(data);
            case WEBP -> webp(data);
            case AVIF -> avif(data);
        };
        if (size == null || size.width() <= 0 || size.height() <= 0) throw new IllegalArgumentException("The image size could not be read");
        return size;
    }

    private static Dimensions jpeg(byte[] data) {
        int position = 2;
        while (position + 9 < data.length) {
            if ((data[position] & 0xFF) != 0xFF) return null;
            int marker = data[position + 1] & 0xFF;
            if (marker == 0xFF) { position++; continue; }
            int length = uint16(data, position + 2);
            if (isJpegFrame(marker)) return new Dimensions(uint16(data, position + 7), uint16(data, position + 5));
            if (length < 2) return null;
            position += 2 + length;
        }
        return null;
    }

    static boolean isJpegFrame(int marker) {
        return marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
    }

    private static Dimensions webp(byte[] data) {
        if (data.length < 30) return null;
        if (startsWith(data, 12, 'V', 'P', '8', ' ')) {
            return new Dimensions(uint16le(data, 26) & 0x3FFF, uint16le(data, 28) & 0x3FFF);
        }
        if (startsWith(data, 12, 'V', 'P', '8', 'L')) {
            int b1 = data[21] & 0xFF, b2 = data[22] & 0xFF, b3 = data[23] & 0xFF, b4 = data[24] & 0xFF;
            return new Dimensions(1 + (((b2 & 0x3F) << 8) | b1), 1 + (((b4 & 0x0F) << 10) | (b3 << 2) | ((b2 & 0xC0) >> 6)));
        }
        if (startsWith(data, 12, 'V', 'P', '8', 'X')) {
            return new Dimensions(1 + uint24le(data, 24), 1 + uint24le(data, 27));
        }
        return null;
    }

    private static boolean isAvif(byte[] data) {
        if (!startsWith(data, 4, 'f', 't', 'y', 'p')) return false;
        int end = Math.min(int32(data, 0), data.length);
        for (int brand = 8; brand + 4 <= end; brand += 4) {
            if (brand == 12) continue; // the minor version sits between the major and the compatible brands
            if (startsWith(data, brand, 'a', 'v', 'i', 'f') || startsWith(data, brand, 'a', 'v', 'i', 's')) return true;
        }
        return false;
    }

    /** The largest {@code ispe} box, because thumbnails and grid tiles carry their own. */
    private static Dimensions avif(byte[] data) {
        Dimensions largest = null;
        long largestArea = 0;
        for (int box = 4; box + 16 <= data.length; box++) {
            if (!startsWith(data, box, 'i', 's', 'p', 'e') || int32(data, box - 4) != ISPE_BOX_BYTES) continue;
            int width = int32(data, box + 8), height = int32(data, box + 12);
            long area = (long) width * height;
            if (width > 0 && height > 0 && area > largestArea) {
                largest = new Dimensions(width, height);
                largestArea = area;
            }
        }
        return largest;
    }

    static boolean startsWith(byte[] data, int offset, int... expected) {
        if (data == null || data.length < offset + expected.length) return false;
        for (int index = 0; index < expected.length; index++) {
            if ((data[offset + index] & 0xFF) != expected[index]) return false;
        }
        return true;
    }

    static int int32(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16) | ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
    }

    static int uint16(byte[] data, int offset) { return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF); }

    static int uint16le(byte[] data, int offset) { return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8); }

    static int uint24le(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8) | ((data[offset + 2] & 0xFF) << 16);
    }
}
