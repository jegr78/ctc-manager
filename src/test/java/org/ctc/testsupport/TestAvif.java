package org.ctc.testsupport;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Builds AVIF files part by part, so that tests can make their headers contradict each other. */
public final class TestAvif {

    public static final int SEQUENCE_HEADER = 1;
    public static final int FRAME_HEADER = 3;
    public static final int TILE_GROUP = 4;
    public static final int FRAME = 6;

    /** One item of the file; the first one is the main picture. */
    public record Item(String type, byte[] data, List<byte[]> properties) { }

    private final List<Item> items = new ArrayList<>();
    private String brands = "avif";
    private byte[] beforeMeta = {};
    private int gridTiles;
    private int extentsPerItem = 1;
    private int constructionMethod;
    private long extraOffset;
    private int itemEntryVersion = 2;
    private boolean sharedData;

    private TestAvif() {
    }

    public static TestAvif with(Item... items) {
        var file = new TestAvif();
        file.items.addAll(List.of(items));
        return file;
    }

    /** A picture that states one size and whose AV1 data has another. */
    public static Item picture(int statedWidth, int statedHeight, int width, int height) {
        return picture(statedWidth, statedHeight, still(width, height));
    }

    public static Item picture(int statedWidth, int statedHeight, byte[] data) {
        return new Item("av01", data, List.of(TestImages.ispe(statedWidth, statedHeight), configuration()));
    }

    /** A grid over the items behind it. */
    public static Item grid(int statedWidth, int statedHeight, int rows, int columns, int width, int height) {
        byte[] data = {0, 0, (byte) (rows - 1), (byte) (columns - 1), (byte) (width >> 8), (byte) width, (byte) (height >> 8), (byte) height};
        return new Item("grid", data, List.of(TestImages.ispe(statedWidth, statedHeight)));
    }

    public TestAvif brands(String brands) {
        this.brands = brands;
        return this;
    }

    public TestAvif beforeMeta(byte[] box) {
        this.beforeMeta = box;
        return this;
    }

    /** Relates the first item to the given number of items behind it. */
    public TestAvif tiles(int count) {
        this.gridTiles = count;
        return this;
    }

    /** Splits the data of every item. */
    public TestAvif extents(int count) {
        this.extentsPerItem = count;
        return this;
    }

    public TestAvif constructionMethod(int method) {
        this.constructionMethod = method;
        return this;
    }

    public TestAvif extraOffset(long offset) {
        this.extraOffset = offset;
        return this;
    }

    public TestAvif itemEntryVersion(int version) {
        this.itemEntryVersion = version;
        return this;
    }

    /** Lets every item use the data of the first one. */
    public TestAvif sharedData() {
        this.sharedData = true;
        return this;
    }

    public byte[] build() {
        byte[] start = TestImages.concat(box("ftyp", ascii(brands.substring(0, 4)), new byte[4], ascii(brands)), beforeMeta);
        var data = new ByteArrayOutputStream();
        var locations = new ByteArrayOutputStream();
        var entries = new ByteArrayOutputStream();
        var properties = new ByteArrayOutputStream();
        var links = new ByteArrayOutputStream();
        int property = 0;
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            int id = i + 1;
            locations.writeBytes(TestImages.concat(number(id, 2), number(constructionMethod, 2), number(0, 2), number(extentsPerItem, 2)));
            int part = item.data().length / extentsPerItem;
            for (int extent = 0; extent < extentsPerItem; extent++) {
                int length = extent == extentsPerItem - 1 ? item.data().length - part * extent : part;
                int written = sharedData ? 0 : data.size();
                locations.writeBytes(number(start.length + 8L + written + part * extent + extraOffset, 8));
                locations.writeBytes(number(length, 4));
            }
            if (!sharedData || i == 0) data.writeBytes(item.data());
            entries.writeBytes(box("infe", number(itemEntryVersion, 1), new byte[3], number(id, 2), new byte[2], ascii(item.type()), new byte[1]));
            links.writeBytes(TestImages.concat(number(id, 2), number(item.properties().size(), 1)));
            for (byte[] own : item.properties()) {
                properties.writeBytes(own);
                links.write(++property);
            }
        }
        byte[] iloc = box("iloc", number(1, 1), new byte[3], number(0x8400, 2), number(items.size(), 2), locations.toByteArray());
        byte[] iinf = box("iinf", new byte[4], number(items.size(), 2), entries.toByteArray());
        byte[] iprp = box("iprp", box("ipco", properties.toByteArray()), box("ipma", new byte[4], number(items.size(), 4), links.toByteArray()));
        return TestImages.concat(start, box("mdat", data.toByteArray()),
                box("meta", new byte[4], box("pitm", new byte[4], number(1, 2)), iloc, iinf, references(), iprp));
    }

    private byte[] references() {
        if (gridTiles == 0) return new byte[0];
        var tiles = new ByteArrayOutputStream();
        for (int i = 0; i < gridTiles; i++) tiles.writeBytes(number(i + 2, 2));
        return box("iref", new byte[4], box("dimg", number(1, 2), number(gridTiles, 2), tiles.toByteArray()));
    }

    /** The AV1 data of a still image as common encoders write it; it holds headers only and cannot be decoded. */
    public static byte[] still(int width, int height) {
        return TestImages.concat(unit(SEQUENCE_HEADER, sequence(width, height)), unit(FRAME, new byte[8]));
    }

    public static byte[] sequence(int width, int height) {
        return bits("000 1 1 00000" + size(width, height) + "000 0 0 0 0000000000000000");
    }

    /** A sequence header that is not limited to still images, whose frames can therefore state more. */
    public static byte[] fullSequence(int width, int height, String operatingPoints, boolean superResolution) {
        return bits("000 0 0 0 0" + operatingPoints + size(width, height) + "0 000 0000 0 1 1" + (superResolution ? "1" : "0") + "00 0000000000000000");
    }

    /** One operating point without layers. */
    public static final String ONE_POINT = "00000 000000000000 00000";

    public static byte[] fullPicture(String operatingPoints, String frameBits) {
        return TestImages.concat(unit(SEQUENCE_HEADER, fullSequence(64, 48, operatingPoints, false)), unit(FRAME, bits(frameBits + "0000000000000000")));
    }

    private static String size(int width, int height) {
        return "1111 1111" + binary(width - 1) + binary(height - 1);
    }

    private static String binary(int value) {
        return String.format("%16s", Integer.toBinaryString(value)).replace(' ', '0');
    }

    public static byte[] unit(int type, byte[] content) {
        if (content.length > 127) throw new IllegalArgumentException("only short units");
        return TestImages.concat(new byte[] {(byte) (type << 3 | 2), (byte) content.length}, content);
    }

    /** The configuration of an AV1 picture, optionally with units of its own. */
    public static byte[] configuration(byte[]... units) {
        return box("av1C", new byte[] {(byte) 0x81, 0, 0, 0}, TestImages.concat(units));
    }

    public static byte[] bits(String text) {
        String digits = text.replace(" ", "");
        byte[] bytes = new byte[(digits.length() + 7) / 8];
        for (int i = 0; i < digits.length(); i++) if (digits.charAt(i) == '1') bytes[i / 8] |= (byte) (0x80 >> i % 8);
        return bytes;
    }

    public static byte[] box(String type, byte[]... content) {
        byte[] body = TestImages.concat(content);
        return TestImages.concat(number(body.length + 8L, 4), ascii(type), body);
    }

    private static byte[] number(long value, int bytes) {
        byte[] result = new byte[bytes];
        for (int i = 0; i < bytes; i++) result[i] = (byte) (value >> 8 * (bytes - 1 - i));
        return result;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }
}
