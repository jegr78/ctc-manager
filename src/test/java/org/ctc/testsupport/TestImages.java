package org.ctc.testsupport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.zip.CRC32;

/** Real image files and minimal image headers that carry a pixel size, for upload and parsing tests. */
public final class TestImages {
    private TestImages() { }

    /** A real 64x48 image: {@code opaque}, {@code alpha} or the two-frame {@code animated} as {@code .webp} or {@code .avif}. */
    public static byte[] fixture(String name) {
        try (var in = TestImages.class.getResourceAsStream("/images/" + name)) {
            return in.readAllBytes();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    public static byte[] png(int width, int height) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 'I', 'H', 'D', 'R'});
        out.writeBytes(int32(width));
        out.writeBytes(int32(height));
        out.writeBytes(new byte[] {8, 6, 0, 0, 0});
        return out.toByteArray();
    }

    /** A PNG that ImageIO decodes to the stated size although it holds no pixels. */
    public static byte[] pngWithoutPixels(int width, int height) {
        return concat(Arrays.copyOf(png(width, height), 8), chunk("IHDR", concat(int32(width), int32(height), new byte[] {8, 0, 0, 0, 0})),
                chunk("IDAT", new byte[] {0x78, (byte) 0x9C, 3, 0, 0, 0, 0, 1}), chunk("IEND", new byte[0]));
    }

    /** A GIF with a comment, a size for its screen and one for each frame, given as width and height; no frame holds pixels. */
    public static byte[] gif(int screenWidth, int screenHeight, int... frames) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(concat(ascii("GIF89a"), int16le(screenWidth), int16le(screenHeight), new byte[] {(byte) 0x80, 0, 0, 0, 0, 0, -1, -1, -1},
                new byte[] {0x21, (byte) 0xFE, 4}, ascii(",,,,"), new byte[] {0}));
        for (int i = 0; i < frames.length; i += 2) {
            out.writeBytes(concat(new byte[] {0x2C, 0, 0, 0, 0}, int16le(frames[i]), int16le(frames[i + 1]), new byte[] {0, 2, 1, 0x2C, 0}));
        }
        out.write(0x3B);
        return out.toByteArray();
    }

    /** An animated WebP with a canvas and one frame that states the size of its lossy picture, with unused bytes behind it. */
    public static byte[] webpAnimation(int canvas, int frameWidth, int frameHeight, int pictureWidth, int pictureHeight, int unused) {
        byte[] picture = Arrays.copyOfRange(webpLossy(pictureWidth, pictureHeight), 12, 30);
        picture[4] = 10;
        byte[] frame = new byte[24];
        System.arraycopy(ascii("ANMF"), 0, frame, 0, 4);
        frame[4] = (byte) (16 + picture.length + unused);
        put24le(frame, 14, frameWidth - 1);
        put24le(frame, 17, frameHeight - 1);
        byte[] header = webpExtended(canvas, canvas);
        header[16] = 10;
        header[20] = 2;
        return concat(header, frame, picture, new byte[unused]);
    }

    private static byte[] int16le(int value) {
        return new byte[] {(byte) value, (byte) (value >> 8)};
    }

    /** The PNG with a chunk behind its header that declares two animation frames. */
    public static byte[] animated(byte[] png) {
        int header = 33;
        return concat(Arrays.copyOf(png, header), chunk("acTL", concat(int32(2), int32(0))),
                Arrays.copyOfRange(png, Math.min(header, png.length), png.length));
    }

    /** A PNG chunk with length and checksum. */
    public static byte[] chunk(String type, byte[] content) {
        byte[] body = concat(ascii(type), content);
        var checksum = new CRC32();
        checksum.update(body);
        return concat(int32(content.length), body, int32((int) checksum.getValue()));
    }

    /** A JPEG with an APP0 segment before its baseline frame header. */
    public static byte[] jpeg(int width, int height) {
        return new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 4, 'J', 'F',
                (byte) 0xFF, (byte) 0xC0, 0, 17, 8, (byte) (height >> 8), (byte) height, (byte) (width >> 8), (byte) width, 3, 0, 0, 0, 0};
    }

    /** The JPEG with an EXIF orientation that turns it by 90 degrees. */
    public static byte[] turned(byte[] jpeg) {
        byte[] orientation = {'E', 'x', 'i', 'f', 0, 0, 'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0};
        return concat(Arrays.copyOf(jpeg, 2), new byte[] {(byte) 0xFF, (byte) 0xE1, 0, (byte) (orientation.length + 2)}, orientation,
                Arrays.copyOfRange(jpeg, 2, jpeg.length));
    }

    /** A JPEG header followed by scans that hold a stuffed byte and a restart marker each. */
    public static byte[] jpegWithScans(int scans) {
        byte[] frame = {(byte) 0xFF, (byte) 0xC0, 0, 11, 8, 0, 48, 0, 64, 1, 1, 0x11, 0};
        byte[] scan = {(byte) 0xFF, (byte) 0xDA, 0, 8, 1, 1, 0, 0, 63, 0, 0x12, (byte) 0xFF, 0, 0x34, (byte) 0xFF, (byte) 0xD0, 0x56};
        var out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xD8});
        out.writeBytes(frame);
        for (int i = 0; i < scans; i++) out.writeBytes(scan);
        out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xD9});
        return out.toByteArray();
    }

    public static byte[] webpExtended(int width, int height) {
        byte[] data = riff("VP8X", 30);
        put24le(data, 24, width - 1);
        put24le(data, 27, height - 1);
        return data;
    }

    public static byte[] webpLossless(int width, int height) {
        byte[] data = riff("VP8L", 30);
        int w = width - 1, h = height - 1;
        data[20] = 0x2F;
        data[21] = (byte) w;
        data[22] = (byte) (((w >> 8) & 0x3F) | ((h & 0x03) << 6));
        data[23] = (byte) (h >> 2);
        data[24] = (byte) ((h >> 10) & 0x0F);
        return data;
    }

    public static byte[] webpLossy(int width, int height) {
        byte[] data = riff("VP8 ", 30);
        data[26] = (byte) width;
        data[27] = (byte) (width >> 8);
        data[28] = (byte) height;
        data[29] = (byte) (height >> 8);
        return data;
    }

    /** The {@code ftyp} box that opens an AVIF or HEIF file. */
    public static byte[] ftyp(String majorBrand, String... compatibleBrands) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(int32(16 + 4 * compatibleBrands.length));
        out.writeBytes(ascii("ftyp" + majorBrand));
        out.writeBytes(int32(0));
        out.writeBytes(ascii(String.join("", compatibleBrands)));
        return out.toByteArray();
    }

    /** The {@code ispe} box that stores the pixel size of one AVIF item. */
    public static byte[] ispe(int width, int height) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(int32(20));
        out.writeBytes(ascii("ispe"));
        out.writeBytes(int32(0));
        out.writeBytes(int32(width));
        out.writeBytes(int32(height));
        return out.toByteArray();
    }

    /**
     * The {@code opaque.avif} fixture with another real size. Its {@code ispe} box uses a 64-bit box length, which
     * {@code ImageContent} does not read, so only the unused 64x48 box at the end counts as the declared size.
     */
    public static byte[] avifWithHiddenSize(int width, int height) {
        byte[] file = fixture("opaque.avif");
        int box = indexOf(file, "ispe") - 4;
        for (String container : new String[] {"meta", "iprp", "ipco"}) file[indexOf(file, container) - 1] += 8;
        int payload = indexOf(file, "mdat") + 4;
        int offset = indexOf(file, "iloc") + 16;
        System.arraycopy(int32(payload + 8), 0, file, offset, 4);
        byte[] hidden = concat(int32(1), ascii("ispe"), int32(0), int32(28), int32(0), int32(width), int32(height));
        return concat(Arrays.copyOf(file, box), hidden, Arrays.copyOfRange(file, box + 20, file.length),
                int32(28), ascii("free"), ispe(64, 48));
    }

    /**
     * The JPEG with a second frame header of 64x48 pixels that {@code ImageContent} finds first: it reads a length
     * behind the restart marker at the start, while a decoder goes on with the real header.
     */
    public static byte[] jpegWithHiddenSize(byte[] jpeg) {
        byte[] start = concat(Arrays.copyOf(jpeg, 2), new byte[] {(byte) 0xFF, (byte) 0xD0}, Arrays.copyOfRange(jpeg, 2, jpeg.length));
        int decoy = 4 + (((start[4] & 0xFF) << 8) | (start[5] & 0xFF));
        if (start.length > decoy) throw new IllegalArgumentException("The JPEG is too long");
        byte[] small = jpeg(64, 48);
        return concat(Arrays.copyOf(start, decoy), Arrays.copyOfRange(small, 8, small.length));
    }

    /** The WebP picture in a container that states another canvas. */
    public static byte[] webpWithCanvas(byte[] webp, int width, int height) {
        byte[] canvas = Arrays.copyOfRange(webpExtended(width, height), 12, 30);
        canvas[4] = 10;
        byte[] file = concat(Arrays.copyOf(webp, 12), canvas, Arrays.copyOfRange(webp, 12, webp.length));
        int size = file.length - 8;
        for (int i = 0; i < 4; i++) file[4 + i] = (byte) (size >> 8 * i);
        return file;
    }

    /** The PNG with a second header behind its own that states another size. */
    public static byte[] pngWithSecondSize(byte[] png, int width, int height) {
        byte[] second = chunk("IHDR", concat(int32(width), int32(height), new byte[] {8, 6, 0, 0, 0}));
        return concat(Arrays.copyOf(png, 33), second, Arrays.copyOfRange(png, 33, png.length));
    }

    private static int indexOf(byte[] data, String type) {
        return new String(data, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf(type);
    }

    public static byte[] concat(byte[]... parts) {
        var out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.writeBytes(part);
        return out.toByteArray();
    }

    private static byte[] ascii(String text) {
        return text.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }

    private static byte[] riff(String chunk, int length) {
        byte[] data = new byte[length];
        System.arraycopy("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, data, 0, 4);
        System.arraycopy(("WEBP" + chunk).getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, data, 8, 8);
        return data;
    }

    private static void put24le(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >> 8);
        data[offset + 2] = (byte) (value >> 16);
    }

    private static byte[] int32(int value) {
        return new byte[] {(byte) (value >> 24), (byte) (value >> 16), (byte) (value >> 8), (byte) value};
    }
}
