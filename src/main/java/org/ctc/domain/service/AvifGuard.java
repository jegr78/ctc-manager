package org.ctc.domain.service;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.service.ImageContent.Dimensions;

/**
 * Reads how large the pictures inside an AVIF file really are. Browsers show the size the container states, but decode
 * the AV1 frame, which can be thousands of times larger. Anything unusual is refused as {@link UncheckableAvifException}.
 */
public final class AvifGuard {

    private static final int MAX_ITEMS = 1024;
    private static final int MAX_NESTED_BOXES = 4096;
    /** Pictures may share data, so together they can state more bytes than the file has. */
    private static final int SHARED_BYTES = 8 * 1024 * 1024;

    private static final Set<String> METADATA_TYPES = Set.of("Exif", "mime");
    private static final Set<String> META_BOXES = Set.of("hdlr", "pitm", "iloc", "iinf", "iref", "iprp", "idat", "dinf", "free", "skip");
    private static final Set<String> PROPERTIES = Set.of("ispe", "av1C", "colr", "pixi", "pasp", "clap", "irot", "imir", "auxC",
            "clli", "mdcv", "cclv", "amve", "udes", "free", "skip");
    private static final Set<String> LAYER_PROPERTIES = Set.of("a1op", "a1lx", "lsel");

    /**
     * @param widest the largest width of all pictures in the file, thumbnails and transparency included
     * @param highest the largest height of all pictures
     * @param largestArea the pixels of the largest picture; the tiles of a grid count together
     * @param totalArea the pixels of all pictures
     */
    public record Pictures(int widest, int highest, long largestArea, long totalArea) { }

    private record Box(String type, ByteWindow content) { }

    private record Extent(boolean inFile, long offset, long length) { }

    private final ByteWindow file;
    private ByteWindow itemData;
    private long remainingBytes;

    private AvifGuard(byte[] data) {
        this.file = new ByteWindow(data);
        this.remainingBytes = (long) data.length + SHARED_BYTES;
    }

    /**
     * Compares the stated size of every picture with its AV1 frame.
     *
     * @throws BusinessRuleException when a picture has another size than the file states
     * @throws UncheckableAvifException when the file is damaged, animated, layered or otherwise not understood
     */
    public static Pictures inspect(byte[] data) {
        return new AvifGuard(data).pictures();
    }

    /**
     * Refuses a file that states another size than it has and passes files that cannot be checked, for uploads by the
     * league's own administration.
     */
    public static void requireStatedSize(byte[] data) {
        try {
            inspect(data);
        } catch (UncheckableAvifException unknown) {
            // Animated and layered images are valid files.
        }
    }

    private Pictures pictures() {
        var meta = boxes(meta(), META_BOXES);
        itemData = meta.get("idat");
        long primary = primaryItem(required(meta, "pitm"));
        var types = itemTypes(required(meta, "iinf"));
        var extents = extents(required(meta, "iloc"));
        var properties = properties(required(meta, "iprp"));
        var tiles = tiles(meta.get("iref"));

        var frames = new HashMap<Long, Dimensions>();
        int widest = 0;
        int highest = 0;
        long largest = 0;
        long total = 0;
        for (var item : types.entrySet()) {
            if (!"av01".equals(item.getValue())) continue;
            var own = propertiesOf(item.getKey(), properties);
            var stated = statedSize(own);
            var frame = Av1Frame.size(content(extents.get(item.getKey())));
            if (!frame.equals(stated)) throw new BusinessRuleException("The AVIF image holds a picture of another size than it states");
            Av1Frame.requireSameSize(required(own, "av1C"), frame);
            frames.put(item.getKey(), frame);
            widest = Math.max(widest, frame.width());
            highest = Math.max(highest, frame.height());
            largest = Math.max(largest, area(frame));
            total += area(frame);
        }
        for (var item : types.entrySet()) {
            if (!"grid".equals(item.getValue())) continue;
            var stated = statedSize(propertiesOf(item.getKey(), properties));
            long tileArea = tileArea(content(extents.get(item.getKey())), stated, tiles.get(item.getKey()), frames);
            widest = Math.max(widest, stated.width());
            highest = Math.max(highest, stated.height());
            largest = Math.max(largest, Math.max(tileArea, area(stated)));
        }
        String primaryType = types.get(primary);
        if (!"av01".equals(primaryType) && !"grid".equals(primaryType)) throw new UncheckableAvifException("the file has no main picture");
        return new Pictures(widest, highest, largest, total);
    }

    /** The file starts with its type; image data and free space may stand before the one description of the items. */
    private ByteWindow meta() {
        var type = box(file, true);
        if (!"ftyp".equals(type.type())) throw new UncheckableAvifException("the file does not start with its type");
        type.content().skip(8);
        var brands = type.content();
        while (!brands.isEmpty()) {
            if ("avis".equals(name(brands))) throw new UncheckableAvifException("animated AVIF images are not supported", hasMovie());
        }
        while (true) {
            var box = box(file, true);
            switch (box.type()) {
                case "meta" -> {
                    requireVersion(box.content(), 0);
                    return box.content();
                }
                case "mdat", "free", "skip" -> { }
                default -> throw new UncheckableAvifException("the file has an unknown part");
            }
        }
    }

    private boolean hasMovie() {
        while (!file.isEmpty()) {
            if ("moov".equals(box(file, true).type())) return true;
        }
        return false;
    }

    private static Box box(ByteWindow parent, boolean topLevel) {
        long size = parent.uint32();
        String type = name(parent);
        long header = 8;
        if (size == 1) {
            size = parent.uint(8);
            header = 16;
        } else if (size == 0 && topLevel) {
            return new Box(type, parent.take(parent.remaining()));
        }
        return new Box(type, parent.take(size - header));
    }

    /** The boxes by type; a second one of the same type is refused, because decoders could pick either. */
    private static Map<String, ByteWindow> boxes(ByteWindow parent, Set<String> known) {
        var found = new HashMap<String, ByteWindow>();
        while (!parent.isEmpty()) {
            var box = box(parent, false);
            if (!known.contains(box.type())) throw new UncheckableAvifException("the file has an unknown part");
            if ("free".equals(box.type()) || "skip".equals(box.type())) continue;
            if (found.put(box.type(), box.content()) != null) throw new UncheckableAvifException("the file describes a part twice");
        }
        return found;
    }

    private static long primaryItem(ByteWindow pitm) {
        return pitm.uint(requireVersion(pitm, 1) == 0 ? 2 : 4);
    }

    private static Map<Long, String> itemTypes(ByteWindow iinf) {
        long count = iinf.uint(requireVersion(iinf, 1) == 0 ? 2 : 4);
        if (count > MAX_ITEMS) throw new UncheckableAvifException("the file has too many parts");
        var types = new HashMap<Long, String>();
        for (long i = 0; i < count; i++) {
            var box = box(iinf, false);
            if (!"infe".equals(box.type())) throw new UncheckableAvifException("the file has an unknown part");
            var entry = box.content();
            int version = requireVersion(entry, 3);
            if (version < 2) throw new UncheckableAvifException("the file has an old list of its parts");
            long id = entry.uint(version == 2 ? 2 : 4);
            if (entry.uint16() != 0) throw new UncheckableAvifException("the file is protected");
            String type = name(entry);
            if (!"av01".equals(type) && !"grid".equals(type) && !METADATA_TYPES.contains(type)) {
                throw new UncheckableAvifException("the file combines pictures in an unknown way");
            }
            if (types.put(id, type) != null) throw new UncheckableAvifException("the file describes a part twice");
        }
        return types;
    }

    private static Map<Long, List<Extent>> extents(ByteWindow iloc) {
        int version = requireVersion(iloc, 2);
        int sizes = iloc.uint16();
        int offsetSize = fieldSize(sizes >> 12);
        int lengthSize = fieldSize(sizes >> 8 & 15);
        int baseSize = fieldSize(sizes >> 4 & 15);
        int indexSize = version == 0 ? 0 : fieldSize(sizes & 15);
        long count = iloc.uint(version == 2 ? 4 : 2);
        if (count > MAX_ITEMS) throw new UncheckableAvifException("the file has too many parts");
        var result = new HashMap<Long, List<Extent>>();
        for (long i = 0; i < count; i++) {
            long id = iloc.uint(version == 2 ? 4 : 2);
            int method = version == 0 ? 0 : iloc.uint16();
            if (method > 1 || iloc.uint16() != 0) throw new UncheckableAvifException("the image data lies outside the file");
            long base = iloc.uint(baseSize);
            int parts = iloc.uint16();
            var extents = new ArrayList<Extent>();
            for (int part = 0; part < parts; part++) {
                iloc.skip(indexSize);
                long offset = iloc.uint(offsetSize);
                long length = iloc.uint(lengthSize);
                if (length == 0) throw new UncheckableAvifException("a part of the image data has no length");
                extents.add(new Extent(method == 0, sum(base, offset), length));
            }
            if (result.put(id, extents) != null) throw new UncheckableAvifException("the file describes a part twice");
        }
        return result;
    }

    private static int fieldSize(int bytes) {
        if (bytes != 0 && bytes != 4 && bytes != 8) throw new UncheckableAvifException("the file has an unknown field size");
        return bytes;
    }

    private static long sum(long base, long offset) {
        if (base > Long.MAX_VALUE - offset) throw new UncheckableAvifException("a length points outside the file");
        return base + offset;
    }

    /** The data of an item; split data is joined. */
    private ByteWindow content(List<Extent> extents) {
        if (extents == null || extents.isEmpty()) throw new UncheckableAvifException("a picture has no data");
        if (extents.size() == 1) return part(extents.getFirst());
        var joined = new ByteArrayOutputStream();
        for (var extent : extents) part(extent).copyTo(joined);
        return new ByteWindow(joined.toByteArray());
    }

    private ByteWindow part(Extent extent) {
        remainingBytes -= extent.length();
        if (remainingBytes < 0) throw new UncheckableAvifException("the image data overlaps");
        if (extent.inFile()) return file.at(extent.offset(), extent.length());
        if (itemData == null) throw new UncheckableAvifException("a picture has no data");
        return itemData.at(extent.offset(), extent.length());
    }

    /** The properties of every item by its ID. */
    private static Map<Long, List<Box>> properties(ByteWindow iprp) {
        var container = box(iprp, false);
        if (!"ipco".equals(container.type())) throw new UncheckableAvifException("the file has an unknown part");
        var all = new ArrayList<Box>();
        while (!container.content().isEmpty()) {
            if (all.size() == MAX_NESTED_BOXES) throw new UncheckableAvifException("the file has too many parts");
            all.add(box(container.content(), false));
        }
        var byItem = new HashMap<Long, List<Box>>();
        while (!iprp.isEmpty()) {
            var links = box(iprp, false);
            if (!"ipma".equals(links.type())) throw new UncheckableAvifException("the file has an unknown part");
            link(links.content(), all, byItem);
        }
        return byItem;
    }

    private static void link(ByteWindow ipma, List<Box> all, Map<Long, List<Box>> byItem) {
        int version = ipma.uint8();
        if (version > 1) throw new UncheckableAvifException("the file has an unknown version");
        boolean wide = (ipma.uint(3) & 1) == 1;
        long count = ipma.uint32();
        for (long i = 0; i < count; i++) {
            long id = ipma.uint(version == 0 ? 2 : 4);
            int links = ipma.uint8();
            var own = new ArrayList<Box>();
            for (int link = 0; link < links; link++) {
                int index = wide ? ipma.uint16() & 0x7FFF : ipma.uint8() & 0x7F;
                if (index > all.size()) throw new UncheckableAvifException("a picture has an unknown property");
                if (index > 0) own.add(all.get(index - 1));
            }
            if (byItem.put(id, own) != null) throw new UncheckableAvifException("the file describes a part twice");
        }
    }

    /** The size and the configuration of a picture; each must occur once. */
    private static Map<String, ByteWindow> propertiesOf(long item, Map<Long, List<Box>> properties) {
        var own = new HashMap<String, ByteWindow>();
        for (var property : properties.getOrDefault(item, List.of())) {
            if (LAYER_PROPERTIES.contains(property.type())) throw new UncheckableAvifException("the image has several layers", true);
            if (!PROPERTIES.contains(property.type())) throw new UncheckableAvifException("a picture has an unknown property");
            boolean decisive = "ispe".equals(property.type()) || "av1C".equals(property.type());
            // Several items can share a property, so each reads it from its start.
            var content = property.content().at(0, property.content().size());
            if (decisive && own.put(property.type(), content) != null) throw new UncheckableAvifException("a picture has two sizes");
        }
        return own;
    }

    private static Dimensions statedSize(Map<String, ByteWindow> properties) {
        var ispe = required(properties, "ispe");
        requireVersion(ispe, 0);
        long width = ispe.uint32();
        long height = ispe.uint32();
        if (width == 0 || height == 0 || width > Integer.MAX_VALUE || height > Integer.MAX_VALUE) {
            throw new UncheckableAvifException("a picture has no usable size");
        }
        return new Dimensions((int) width, (int) height);
    }

    /** The tiles of every grid in their order; other relations do not make a decoder read more pictures. */
    private static Map<Long, List<Long>> tiles(ByteWindow iref) {
        var tiles = new HashMap<Long, List<Long>>();
        if (iref == null) return tiles;
        int idBytes = requireVersion(iref, 1) == 0 ? 2 : 4;
        while (!iref.isEmpty()) {
            var reference = box(iref, false);
            if (!"dimg".equals(reference.type())) continue;
            long grid = reference.content().uint(idBytes);
            int count = reference.content().uint16();
            var targets = new ArrayList<Long>();
            for (int i = 0; i < count; i++) targets.add(reference.content().uint(idBytes));
            if (tiles.put(grid, targets) != null) throw new UncheckableAvifException("the file describes a part twice");
        }
        return tiles;
    }

    private static long tileArea(ByteWindow grid, Dimensions stated, List<Long> tiles, Map<Long, Dimensions> frames) {
        if (grid.uint8() != 0) throw new UncheckableAvifException("the file has an unknown version");
        int fieldBytes = (grid.uint8() & 1) == 0 ? 2 : 4;
        int count = (grid.uint8() + 1) * (grid.uint8() + 1);
        if (grid.uint(fieldBytes) != stated.width() || grid.uint(fieldBytes) != stated.height()) {
            throw new BusinessRuleException("The AVIF image holds a picture of another size than it states");
        }
        if (tiles == null || tiles.size() != count || new HashSet<>(tiles).size() != count) {
            throw new UncheckableAvifException("a grid does not have the tiles it states");
        }
        long area = 0;
        for (long tile : tiles) {
            var frame = frames.get(tile);
            if (frame == null) throw new UncheckableAvifException("a grid has an unknown tile");
            area += area(frame);
        }
        return area;
    }

    private static long area(Dimensions size) {
        return (long) size.width() * size.height();
    }

    private static ByteWindow required(Map<String, ByteWindow> boxes, String type) {
        var found = boxes.get(type);
        if (found == null) throw new UncheckableAvifException("the file lacks a required part");
        return found;
    }

    /** Skips the version and the flags of a box and returns the version. */
    private static int requireVersion(ByteWindow box, int highest) {
        int version = box.uint8();
        box.skip(3);
        if (version > highest) throw new UncheckableAvifException("the file has an unknown version");
        return version;
    }

    private static String name(ByteWindow window) {
        byte[] name = new byte[4];
        for (int i = 0; i < name.length; i++) name[i] = (byte) window.uint8();
        return new String(name, StandardCharsets.ISO_8859_1);
    }
}
