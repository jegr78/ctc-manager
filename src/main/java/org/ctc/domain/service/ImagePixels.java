package org.ctc.domain.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import org.ctc.domain.exception.BusinessRuleException;

/**
 * Limits how many pixels an image may state, read from its headers without decoding it, because a small file can state
 * a picture that fills the memory. The largest size stated anywhere counts, since decoders differ in the header they
 * follow, and an image that cannot be read is refused.
 */
public final class ImagePixels {

    /** Above an 8K picture with 33 million; with 16 bits a channel such an image needs about 320 MB once decoded. */
    public static final long MAX_PIXELS = 40_000_000;
    public static final String TOO_LARGE = "The image is larger than " + MAX_PIXELS / 1_000_000 + " megapixels; make it smaller";
    private static final String DAMAGED = "The image is damaged or of a kind that cannot be checked; save it again as PNG, JPEG or WebP";

    private long largest;
    /** Why the image cannot be trusted, null when it can. */
    private String damage;
    private boolean image;

    private ImagePixels() { }

    /** Why the image must not be decoded, null when it may. Files of other kinds pass. */
    public static String problem(byte[] data) {
        var pixels = inspect(data);
        return pixels.largest > MAX_PIXELS ? TOO_LARGE : pixels.damage;
    }

    public static boolean isTooLarge(byte[] data) { return inspect(data).largest > MAX_PIXELS; }

    private static ImagePixels inspect(byte[] data) {
        var pixels = new ImagePixels();
        try {
            pixels.read(data);
        } catch (IndexOutOfBoundsException | IllegalArgumentException end) {
            // The file ends here, or only the simple JPEG reading gave up after the walk had counted every frame.
        }
        if (pixels.image && pixels.largest == 0) pixels.damage = DAMAGED;
        return pixels;
    }

    /** @throws BusinessRuleException with the {@link #problem} of the file */
    public static void requireAllowed(byte[] data) {
        String problem = problem(data);
        if (problem != null) throw new BusinessRuleException(problem);
    }

    /**
     * Reads the image like {@link ImageIO#read}, null without a reader, after the reader itself has named a size within
     * the limit.
     *
     * @throws BusinessRuleException when the image is not allowed
     */
    public static BufferedImage decode(byte[] data) throws IOException {
        requireAllowed(data);
        return readWithinLimit(data);
    }

    static BufferedImage readWithinLimit(byte[] data) throws IOException {
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) throw new BusinessRuleException(TOO_LARGE);
                return reader.read(0, reader.getDefaultReadParam());
            } finally {
                reader.dispose();
            }
        }
    }

    private void read(byte[] data) {
        if (ImageContent.isGif(data)) {
            image = true;
            readGif(data);
            return;
        }
        var format = ImageContent.detect(data);
        if (format == null) return;
        image = true;
        switch (format) {
            case PNG -> readPng(data);
            case JPEG -> readJpeg(data);
            case WEBP -> readWebp(data);
            case AVIF -> readAvif(data);
        }
    }

    /** Clamped, so that two sides of 32 bits never overflow a long. */
    private void add(long width, long height) {
        largest = Math.max(largest, Math.min(width, Integer.MAX_VALUE) * Math.min(height, Integer.MAX_VALUE));
    }

    private void readPng(byte[] data) {
        long chunk = 8;
        while (chunk + 16 <= data.length) {
            int start = (int) chunk;
            if (ImageContent.startsWith(data, start + 4, 'I', 'H', 'D', 'R')) add(uint32(data, start + 8), uint32(data, start + 12));
            chunk += 12 + uint32(data, start);
        }
    }

    /** Follows the markers like {@link ImageContent#jpegScans} and also takes the frame header the simple reading finds. */
    private void readJpeg(byte[] data) {
        boolean frame = false;
        int position = 2;
        while (position + 1 < data.length) {
            if (!ImageContent.isMarker(data, position)) {
                position++;
                continue;
            }
            int marker = data[position + 1] & 0xFF;
            position += 2;
            // ImageIO skips a first image that holds only tables and decodes the next one.
            if (marker == 0xD9 && frame) break;
            boolean standalone = marker < 0xC0 || marker >= 0xD0 && marker <= 0xD9;
            if (standalone) continue;
            if (ImageContent.isJpegFrame(marker) && position + 7 <= data.length) {
                frame = true;
                add(ImageContent.uint16(data, position + 5), ImageContent.uint16(data, position + 3));
            }
            if (position + 1 >= data.length) break;
            position += Math.max(2, ImageContent.uint16(data, position));
        }
        var simple = ImageContent.dimensions(data);
        add(simple.width(), simple.height());
    }

    /** Walks the chunks of the file and, one level deep, those of its animation frames. */
    private void readWebp(byte[] data) {
        long chunk = 12;
        long frameEnd = 0;
        while (true) {
            if (frameEnd > 0 && chunk + 8 > frameEnd) {
                chunk = frameEnd;
                frameEnd = 0;
            }
            if (chunk + 8 > data.length) return;
            int start = (int) chunk;
            int content = start + 8;
            long size = littleEndian32(data, start + 4);
            chunk = content + size + (size & 1);
            if (ImageContent.startsWith(data, start, 'V', 'P', '8', 'X')) {
                add(1L + ImageContent.uint24le(data, content + 4), 1L + ImageContent.uint24le(data, content + 7));
            } else if (ImageContent.startsWith(data, start, 'V', 'P', '8', ' ')) {
                add(ImageContent.uint16le(data, content + 6) & 0x3FFF, ImageContent.uint16le(data, content + 8) & 0x3FFF);
            } else if (ImageContent.startsWith(data, start, 'V', 'P', '8', 'L')) {
                long bits = littleEndian32(data, content + 1);
                add(1 + (bits & 0x3FFF), 1 + (bits >> 14 & 0x3FFF));
            } else if (ImageContent.startsWith(data, start, 'A', 'N', 'M', 'F')) {
                if (frameEnd > 0) {
                    damage = DAMAGED;
                    return;
                }
                add(1L + ImageContent.uint24le(data, content + 6), 1L + ImageContent.uint24le(data, content + 9));
                frameEnd = chunk;
                chunk = content + 16L;
            }
        }
    }

    /** Animated and layered files pass with the sizes their boxes state, because {@link AvifGuard} reads only plain ones. */
    private void readAvif(byte[] data) {
        for (int box = 4; box + 16 <= data.length; box++) {
            if (data[box] != 'i' && data[box] != 's' && data[box] != 't') continue;
            long length = uint32(data, box - 4);
            // Image data can hold the name of a box by chance, but hardly with a length that fits into the file.
            if (length > 1 && box - 4 + length > data.length) continue;
            int content = length == 1 ? box + 12 : box + 4;
            int version = data[content];
            if (ImageContent.startsWith(data, box, 'i', 's', 'p', 'e') && version == 0) {
                addSides(data, content + 4, 0);
            } else if (ImageContent.startsWith(data, box, 't', 'k', 'h', 'd') && (version == 0 || version == 1)) {
                addSides(data, content + (version == 0 ? 76 : 88), 16);
            } else if (ImageContent.startsWith(data, box, 's', 't', 's', 'd') && ImageContent.startsWith(data, content + 12, 'a', 'v', '0', '1')
                    && content + 44 <= data.length) {
                add(ImageContent.uint16(data, content + 40), ImageContent.uint16(data, content + 42));
            }
        }
        try {
            add(AvifGuard.inspect(data).largestArea(), 1);
        } catch (UncheckableAvifException unknown) {
            if (!unknown.isAnimatedOrLayered()) damage = DAMAGED;
        } catch (BusinessRuleException otherSize) {
            damage = otherSize.getMessage();
        }
    }

    /**
     * A GIF states a size for its screen and one for every frame; browsers enlarge the screen to hold the first frame
     * where it lies. Only the end of the file may cut the blocks short, because browsers show such files as well.
     */
    private void readGif(byte[] data) {
        damage = DAMAGED;
        add(ImageContent.uint16le(data, 6), ImageContent.uint16le(data, 8));
        int position = 13 + colorTable(data[10]);
        while (position < data.length) {
            int block = data[position] & 0xFF;
            if (block == 0x3B) return;
            if (block == 0x2C) {
                add(ImageContent.uint16le(data, position + 1) + ImageContent.uint16le(data, position + 5),
                        ImageContent.uint16le(data, position + 3) + ImageContent.uint16le(data, position + 7));
                damage = null;
                position = afterSubBlocks(data, position + 11 + colorTable(data[position + 9]));
            } else if (block == 0x21) {
                if (!hasExpectedLength(data, position)) {
                    damage = DAMAGED;
                    return;
                }
                position = afterSubBlocks(data, position + 2);
            } else if (block == 0) {
                // Padding that some decoders skip.
                position++;
            } else {
                damage = DAMAGED;
                return;
            }
        }
    }

    /** Decoders take these lengths for granted and would go on at another place if a file stated a different one. */
    private static boolean hasExpectedLength(byte[] data, int extension) {
        if (extension + 2 >= data.length) return true;
        int length = data[extension + 2] & 0xFF;
        return switch (data[extension + 1] & 0xFF) {
            case 0xF9 -> length == 4 && (extension + 7 >= data.length || data[extension + 7] == 0);
            case 0x01 -> length == 12;
            case 0xFF -> length > 0;
            default -> true;
        };
    }

    private static int colorTable(byte flags) { return (flags & 0x80) == 0 ? 0 : 3 << (flags & 7) + 1; }

    private static int afterSubBlocks(byte[] data, int position) {
        int next = position;
        while (data[next] != 0) next += 1 + (data[next] & 0xFF);
        return next + 1;
    }

    /** Adds a width and the height behind it, without the binary fraction digits. */
    private void addSides(byte[] data, int offset, int fraction) {
        if (offset + 8 <= data.length) add(uint32(data, offset) >> fraction, uint32(data, offset + 4) >> fraction);
    }

    private static long uint32(byte[] data, int offset) { return Integer.toUnsignedLong(ImageContent.int32(data, offset)); }

    private static long littleEndian32(byte[] data, int offset) {
        return ImageContent.uint16le(data, offset) | (long) ImageContent.uint16le(data, offset + 2) << 16;
    }
}
