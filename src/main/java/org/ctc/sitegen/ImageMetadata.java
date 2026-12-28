package org.ctc.sitegen;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.service.AvifGuard;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.UncheckableAvifException;

/**
 * Frees an image file from what states its author, place, time or software, and leaves the picture itself untouched.
 * Each format has a list of the parts a picture needs, and everything else goes.
 */
final class ImageMetadata {
    private static final Set<String> PNG_PICTURE = Set.of("IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "cICP",
            "mDCV", "cLLI", "sBIT", "bKGD", "pHYs", "acTL", "fcTL", "fdAT");
    private static final Set<String> WEBP_PICTURE = Set.of("VP8X", "VP8 ", "VP8L", "ALPH", "ANIM", "ANMF", "ICCP");
    private static final Set<String> AVIF_PICTURE = Set.of("ftyp", "meta", "mdat");
    private static final Set<String> GIF_LOOPS = Set.of("NETSCAPE2.0", "ANIMEXTS1.0");
    private static final String JPEG_EXIF = "Exif\0\0";
    private static final String PNG_EXIF = "eXIf";

    private ImageMetadata() { }

    /**
     * The file without EXIF, XMP, IPTC and text, of which only the orientation of the picture stays; null when it is
     * damaged, no image or a WebP or AVIF with anything but its picture. An animated or layered AVIF is never cleaned.
     */
    static byte[] removed(byte[] image) {
        try {
            if (ImageContent.isGif(image)) return gif(image);
            var format = ImageContent.detect(image);
            if (format == null) return null;
            return switch (format) {
                case PNG -> png(image);
                case JPEG -> jpeg(image);
                case WEBP -> isPlainWebp(image) ? image : null;
                case AVIF -> isPlainAvif(image) ? image : null;
            };
        } catch (IndexOutOfBoundsException | BusinessRuleException | UncheckableAvifException damaged) {
            return null;
        }
    }

    /** Whether a file that {@link #removed} returned holds an orientation, which {@code ImageIO} ignores. */
    static boolean isTurned(byte[] cleaned) {
        return holds(cleaned, JPEG_EXIF) || holds(cleaned, PNG_EXIF);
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
            int orientation = PNG_EXIF.equals(type) ? orientation(image, chunk + 8, length) : 1;
            if (orientation > 1) {
                byte[] exif = latin(PNG_EXIF + exif(orientation));
                var checksum = new CRC32();
                checksum.update(exif);
                out.writeBytes(ByteBuffer.allocate(exif.length + 8).putInt(exif.length - 4).put(exif).putInt((int) checksum.getValue()).array());
            }
            if ("IEND".equals(type)) return out.toByteArray();
            chunk += length + 12;
        }
    }

    private static byte[] jpeg(byte[] image) {
        var out = new ByteArrayOutputStream();
        out.write(image, 0, 2);
        int position = 2;
        while (true) {
            if (image[position] != -1) return null;
            int marker = image[position + 1] & 0xFF;
            if (marker == 0xFF) {
                position++;
                continue;
            }
            if (marker == 0xD9) {
                out.write(image, position, 2);
                return out.toByteArray();
            }
            // These markers have no length, so the bytes behind them would pass for one.
            if (marker <= 0x01 || marker >= 0xD0 && marker <= 0xD8) return null;
            int length = ByteBuffer.wrap(image).getShort(position + 2) & 0xFFFF;
            String content = latin(image, position + 4, length - 2);
            if (marker == 0xE0 && content.startsWith("JFIF\0")) {
                segment(out, marker, content.substring(0, 12) + "\0\0");
            } else if (marker == 0xEE && content.startsWith("Adobe")) {
                segment(out, marker, content.substring(0, 12));
            } else if (marker == 0xE1 && content.startsWith(JPEG_EXIF)) {
                int orientation = orientation(image, position + 10, length - 8);
                if (orientation > 1) segment(out, marker, JPEG_EXIF + exif(orientation));
            } else if (marker == 0xE2 && content.startsWith("ICC_PROFILE\0") || isPictureMarker(marker)) {
                segment(out, marker, content);
            }
            position += length + 2;
            if (marker == 0xDA) {
                int scan = position;
                while (!endsScan(image, position)) position++;
                out.write(image, scan, position - scan);
            }
        }
    }

    /** Frames, tables, scans and the restart interval. */
    private static boolean isPictureMarker(int marker) {
        return marker >= 0xC0 && marker <= 0xCF && marker != 0xC8 || marker >= 0xDA && marker <= 0xDD;
    }

    /** Inside a scan, 0xFF starts a marker unless a stuffed zero or a restart follows. */
    private static boolean endsScan(byte[] image, int position) {
        int next = image[position + 1] & 0xFF;
        return image[position] == -1 && next != 0 && (next < 0xD0 || next > 0xD7);
    }

    private static void segment(ByteArrayOutputStream out, int marker, String content) {
        int length = content.length() + 2;
        out.writeBytes(new byte[] {-1, (byte) marker, (byte) (length >> 8), (byte) length});
        out.writeBytes(latin(content));
    }

    /** The orientation in EXIF data, 1 for upright and for data that states none. */
    private static int orientation(byte[] image, int offset, int length) {
        try {
            var exif = ByteBuffer.wrap(image, offset, length).slice();
            if (exif.get(0) == 'I') exif.order(ByteOrder.LITTLE_ENDIAN);
            int directory = exif.getInt(4);
            int entries = exif.getShort(directory) & 0xFFFF;
            for (int entry = directory + 2; entry < directory + 2 + 12 * entries; entry += 12) {
                int value = exif.getShort(entry + 8);
                boolean number = exif.getShort(entry + 2) == 3;
                if (exif.getShort(entry) == 0x112) return number && value >= 1 && value <= 8 ? value : 1;
            }
        } catch (IndexOutOfBoundsException damaged) {
            // Browsers ignore damaged EXIF data as well.
        }
        return 1;
    }

    /** EXIF data with the orientation as its only entry. */
    private static String exif(int orientation) {
        return "MM\0*\0\0\0\u0008\0\u0001\u0001\u0012\0\u0003\0\0\0\u0001\0" + (char) orientation + "\0\0\0\0\0\0";
    }

    /** The parts of an animation frame follow its header of 16 bytes and are walked like those of the file. */
    private static boolean isPlainWebp(byte[] image) {
        var data = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN);
        long end = 8 + Integer.toUnsignedLong(data.getInt(4));
        long chunk = 12;
        while (chunk < end) {
            String type = latin(image, (int) chunk, 4);
            if (!WEBP_PICTURE.contains(type)) return false;
            long size = Integer.toUnsignedLong(data.getInt((int) chunk + 4));
            chunk += 8 + ("ANMF".equals(type) ? 16 : size + (size & 1));
        }
        return chunk == image.length;
    }

    /** {@link AvifGuard} knows every part of the description, among them some that hold metadata. */
    private static boolean isPlainAvif(byte[] image) {
        var data = ByteBuffer.wrap(image);
        long box = 0;
        while (box < image.length) {
            long size = Integer.toUnsignedLong(data.getInt((int) box));
            if (size == 1) size = data.getLong((int) box + 8);
            if (size < 8 || size > image.length - box || !AVIF_PICTURE.contains(latin(image, (int) box + 4, 4))) return false;
            box += size;
        }
        AvifGuard.inspect(image);
        return Stream.of("Exif", "mime", "udes", "free", "skip").noneMatch(name -> holds(image, name));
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

    private static byte[] latin(String text) { return text.getBytes(StandardCharsets.ISO_8859_1); }
}
