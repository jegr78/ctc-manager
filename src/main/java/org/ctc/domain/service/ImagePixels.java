package org.ctc.domain.service;

import java.util.OptionalLong;
import org.ctc.domain.exception.BusinessRuleException;

/**
 * Limits how many pixels an image may state, read from its headers without decoding it, because a small file can state
 * a picture that fills the memory. Checks no more than that: a damaged file passes and stays a matter of its reader.
 */
public final class ImagePixels {

    /** Above an 8K picture with 33 million; at 4 bytes a pixel one decoded image needs at most 160 MB. */
    public static final long MAX_PIXELS = 40_000_000;
    public static final String TOO_LARGE = "The image is larger than " + MAX_PIXELS / 1_000_000 + " megapixels";

    private long largest;

    private ImagePixels() { }

    /**
     * The pixels of the largest picture a PNG, JPEG, WebP, AVIF or GIF file states anywhere, since decoders differ in the
     * header they follow; empty for another file and for one without a readable size.
     */
    public static OptionalLong stated(byte[] data) {
        var pixels = new ImagePixels();
        try {
            pixels.read(data);
        } catch (RuntimeException damaged) {
            // What was read before the damage still counts, because decoders get that far as well.
        }
        return pixels.largest > 0 ? OptionalLong.of(pixels.largest) : OptionalLong.empty();
    }

    public static boolean isTooLarge(byte[] data) {
        return stated(data).orElse(0) > MAX_PIXELS;
    }

    /** @throws BusinessRuleException with {@link #TOO_LARGE} */
    public static void requireAllowed(byte[] data) {
        if (isTooLarge(data)) throw new BusinessRuleException(TOO_LARGE);
    }

    private void read(byte[] data) {
        if (ImageContent.isGif(data)) {
            readGif(data);
            return;
        }
        var format = ImageContent.detect(data);
        if (format == null) return;
        switch (format) {
            case PNG -> readPng(data);
            case JPEG -> readJpeg(data);
            case WEBP -> readWebp(data);
            case AVIF -> readAvif(data);
        }
    }

    private void add(long width, long height) { largest = Math.max(largest, width * height); }

    private void readPng(byte[] data) {
        long chunk = 8;
        while (chunk + 16 <= data.length) {
            int start = (int) chunk;
            if (ImageContent.startsWith(data, start + 4, 'I', 'H', 'D', 'R')) add(uint31(data, start + 8), uint31(data, start + 12));
            if (ImageContent.startsWith(data, start + 4, 'I', 'D', 'A', 'T')) return;
            chunk += 12 + Integer.toUnsignedLong(ImageContent.int32(data, start));
        }
    }

    /** A PNG side has 31 bits, so that two of them never overflow a long. */
    private static long uint31(byte[] data, int offset) { return ImageContent.int32(data, offset) & Integer.MAX_VALUE; }

    /** Follows the markers like {@link ImageContent#jpegScans}, but also takes the frame header the simple reading finds. */
    private void readJpeg(byte[] data) {
        int position = 2;
        while (position + 1 < data.length) {
            if (!ImageContent.isMarker(data, position)) {
                position++;
                continue;
            }
            int marker = data[position + 1] & 0xFF;
            position += 2;
            if (marker == 0xD9) break;
            boolean standalone = marker < 0xC0 || marker >= 0xD0 && marker <= 0xD8;
            if (standalone) continue;
            if (ImageContent.isJpegFrame(marker) && position + 7 <= data.length) {
                add(ImageContent.uint16(data, position + 5), ImageContent.uint16(data, position + 3));
            }
            if (position + 1 >= data.length) break;
            position += Math.max(2, ImageContent.uint16(data, position));
        }
        var simple = ImageContent.dimensions(data);
        add(simple.width(), simple.height());
    }

    private void readWebp(byte[] data) {
        long chunk = 12;
        while (chunk + 8 <= data.length) {
            int start = (int) chunk;
            int content = start + 8;
            if (ImageContent.startsWith(data, start, 'V', 'P', '8', 'X')) {
                add(1 + ImageContent.uint24le(data, content + 4), 1 + ImageContent.uint24le(data, content + 7));
            } else if (ImageContent.startsWith(data, start, 'V', 'P', '8', ' ')) {
                add(ImageContent.uint16le(data, content + 6) & 0x3FFF, ImageContent.uint16le(data, content + 8) & 0x3FFF);
            } else if (ImageContent.startsWith(data, start, 'V', 'P', '8', 'L')) {
                int bits = ImageContent.uint16le(data, content + 1) | ImageContent.uint16le(data, content + 3) << 16;
                add(1 + (bits & 0x3FFF), 1 + (bits >>> 14 & 0x3FFF));
            } else if (ImageContent.startsWith(data, start, 'A', 'N', 'M', 'F')) {
                add(1 + ImageContent.uint24le(data, content + 6), 1 + ImageContent.uint24le(data, content + 9));
                // The picture of an animation frame follows its header as a chunk inside this one.
                chunk = content + 16L;
                continue;
            }
            long size = ImageContent.uint16le(data, start + 4) | (long) ImageContent.uint16le(data, start + 6) << 16;
            chunk = content + size + (size & 1);
        }
    }

    private void readAvif(byte[] data) {
        var stated = ImageContent.dimensions(data);
        add(stated.width(), stated.height());
        add(AvifGuard.inspect(data).largestArea(), 1);
    }

    /** A GIF states a size for its screen and one for every frame. */
    private void readGif(byte[] data) {
        add(ImageContent.uint16le(data, 6), ImageContent.uint16le(data, 8));
        int position = 13 + colorTable(data[10]);
        while (position < data.length) {
            int block = data[position] & 0xFF;
            if (block == 0x2C) {
                add(ImageContent.uint16le(data, position + 5), ImageContent.uint16le(data, position + 7));
                position = afterSubBlocks(data, position + 11 + colorTable(data[position + 9]));
            } else if (block == 0x21) {
                position = afterSubBlocks(data, position + 2);
            } else {
                return;
            }
        }
    }

    private static int colorTable(byte flags) { return (flags & 0x80) == 0 ? 0 : 3 << (flags & 7) + 1; }

    private static int afterSubBlocks(byte[] data, int position) {
        int next = position;
        while (data[next] != 0) next += 1 + (data[next] & 0xFF);
        return next + 1;
    }
}
