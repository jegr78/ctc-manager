package org.ctc.sitegen;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.ctc.domain.service.ImageContent;

/** Cuts out of an image file what states its author, place, time or software, and leaves the picture itself untouched. */
final class ImageMetadata {
    private static final Set<String> PNG_PICTURE = Set.of("IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "cICP",
            "sBIT", "bKGD", "pHYs", "acTL", "fcTL", "fdAT");
    private static final Set<String> GIF_LOOPS = Set.of("NETSCAPE2.0", "ANIMEXTS1.0");

    private static final Pattern METADATA_MARKER = Pattern.compile("\u00FF[\u00E0-\u00EF\u00FE]");

    private ImageMetadata() { }

    /**
     * The file without EXIF, XMP, IPTC and text; null when it is damaged or no image, or when only new pixels help: for
     * WebP and AVIF with metadata, and for a JPEG with EXIF data, which can turn the picture.
     */
    static byte[] removed(byte[] image) {
        try {
            if (ImageContent.isGif(image)) return gif(image);
            var format = ImageContent.detect(image);
            if (format == null) return null;
            return switch (format) {
                case PNG -> png(image);
                case JPEG -> holds(image, "Exif\0\0") ? null : jpeg(image);
                case WEBP, AVIF -> Stream.of("EXIF", "XMP ", "Exif", "mime", "uuid", "udta").anyMatch(name -> holds(image, name)) ? null : image;
            };
        } catch (IndexOutOfBoundsException damaged) {
            return null;
        }
    }

    static boolean holds(byte[] image, String text) {
        return latin(image, 0, image.length).contains(text);
    }

    private static byte[] png(byte[] image) {
        var out = new ByteArrayOutputStream();
        out.write(image, 0, 8);
        int chunk = 8;
        while (true) {
            int length = ByteBuffer.wrap(image).getInt(chunk);
            String type = latin(image, chunk + 4, 4);
            if (length < 0 || length > image.length - chunk - 12) return null;
            if (PNG_PICTURE.contains(type)) out.write(image, chunk, length + 12);
            if ("IEND".equals(type)) return out.toByteArray();
            chunk += length + 12;
        }
    }

    private static byte[] jpeg(byte[] image) {
        var out = new ByteArrayOutputStream();
        out.write(image, 0, 2);
        int segment = 2;
        while (true) {
            if ((image[segment] & 0xFF) != 0xFF) return null;
            int marker = image[segment + 1] & 0xFF;
            if (marker == 0xDA) break;
            int length = 2 + (ByteBuffer.wrap(image).getShort(segment + 2) & 0xFFFF);
            boolean application = marker >= 0xE0 && marker <= 0xEF;
            boolean needed = marker == 0xE0 || marker == 0xEE || marker == 0xE2 && latin(image, segment + 4, 11).equals("ICC_PROFILE");
            if (marker != 0xFE && (needed || !application)) out.write(image, segment, length);
            segment += length;
        }
        // Behind a scan starts every 0xFF that is no part of the pixels a marker.
        String scans = latin(image, segment, image.length - segment);
        int end = scans.indexOf("\u00FF\u00D9");
        if (end < 0 || METADATA_MARKER.matcher(scans.substring(0, end)).find()) return null;
        out.write(image, segment, end + 2);
        return out.toByteArray();
    }

    private static byte[] gif(byte[] image) {
        var out = new ByteArrayOutputStream();
        int block = 13 + colorTable(image[10]);
        out.write(image, 0, block);
        while (true) {
            int start = block;
            boolean needed = true;
            switch (image[start]) {
                case 0x3B -> {
                    out.write(0x3B);
                    return out.toByteArray();
                }
                case 0x2C -> block = afterSubBlocks(image, start + 11 + colorTable(image[start + 9]));
                case 0x21 -> {
                    int label = image[start + 1] & 0xFF;
                    needed = label == 0xF9 || label == 0xFF && GIF_LOOPS.contains(latin(image, start + 3, 11));
                    block = afterSubBlocks(image, start + 2);
                }
                default -> {
                    return null;
                }
            }
            if (needed) out.write(image, start, block - start);
        }
    }

    private static int colorTable(byte flags) { return (flags & 0x80) == 0 ? 0 : 3 << (flags & 7) + 1; }

    private static int afterSubBlocks(byte[] image, int start) {
        int next = start;
        while (image[next] != 0) next += 1 + (image[next] & 0xFF);
        return next + 1;
    }

    private static String latin(byte[] data, int offset, int length) {
        return new String(data, offset, length, StandardCharsets.ISO_8859_1);
    }
}
