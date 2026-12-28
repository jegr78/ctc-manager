package org.ctc.domain.service;

import org.ctc.domain.service.ImageContent.Dimensions;

/** Reads the size of the single key frame in the AV1 data of one AVIF item. */
final class Av1Frame {

    private static final int SEQUENCE_HEADER = 1;
    private static final int TEMPORAL_DELIMITER = 2;
    private static final int FRAME_HEADER = 3;
    private static final int TILE_GROUP = 4;
    private static final int METADATA = 5;
    private static final int FRAME = 6;
    private static final int PADDING = 15;
    private static final int KEY_FRAME = 0;
    /** The sequence header leaves the choice to each frame. */
    private static final int SELECT = 2;

    private record Sequence(Dimensions size, boolean reducedStill, boolean frameIds, int frameIdBits, int screenContentTools,
                            int integerMotion, int orderHintBits, boolean superres) { }

    private Av1Frame() {
    }

    /** The size the decoder will allocate for the item, whose data holds one sequence header and one shown key frame. */
    static Dimensions size(ByteWindow item) {
        Sequence sequence = null;
        boolean frame = false;
        boolean tilesFollow = false;
        while (!item.isEmpty()) {
            int header = item.uint8();
            var unit = unit(item, header);
            switch (header >> 3) {
                case SEQUENCE_HEADER -> {
                    if (sequence != null) throw new UncheckableAvifException("an image has several sequence headers");
                    sequence = sequence(unit);
                }
                case FRAME, FRAME_HEADER -> {
                    if (sequence == null) throw new UncheckableAvifException("a frame has no sequence header");
                    if (frame) throw new UncheckableAvifException("an image has several frames");
                    frame = true;
                    tilesFollow = header >> 3 == FRAME_HEADER;
                    requireWholeKeyFrame(unit, sequence);
                }
                case TILE_GROUP -> {
                    if (!tilesFollow) throw new UncheckableAvifException("tiles have no frame header");
                }
                case TEMPORAL_DELIMITER, METADATA, PADDING -> { }
                default -> throw new UncheckableAvifException("the image data has an unknown part");
            }
        }
        if (!frame) throw new UncheckableAvifException("an image has no frame");
        return sequence.size();
    }

    /** Compares the copies of the sequence header in the item's configuration with its size. */
    static void requireSameSize(ByteWindow configuration, Dimensions size) {
        configuration.skip(4);
        while (!configuration.isEmpty()) {
            int header = configuration.uint8();
            var unit = unit(configuration, header);
            if (header >> 3 == SEQUENCE_HEADER && !sequence(unit).size().equals(size)) {
                throw new UncheckableAvifException("the configuration states another size than the image data");
            }
        }
    }

    /** The content of a unit; the low bits of its header are an extension flag, a size flag and a reserved bit. */
    private static ByteWindow unit(ByteWindow data, int header) {
        boolean sized = (header & 2) != 0;
        if ((header & 0b1000_0101) != 0) throw new UncheckableAvifException("the image data has layers or an unknown header");
        return data.take(sized ? leb128(data) : data.remaining());
    }

    private static long leb128(ByteWindow data) {
        long value = 0;
        for (int i = 0; i < 8; i++) {
            int next = data.uint8();
            value |= (next & 0x7FL) << 7 * i;
            if ((next & 0x80) == 0) return value;
        }
        throw new UncheckableAvifException("a length in the image data has no end");
    }

    private static Sequence sequence(ByteWindow bits) {
        bits.bits(3);
        bits.flag();
        boolean reduced = bits.flag();
        if (reduced) bits.bits(5);
        else operatingPoint(bits);
        int widthBits = (int) bits.bits(4) + 1;
        int heightBits = (int) bits.bits(4) + 1;
        var size = new Dimensions((int) bits.bits(widthBits) + 1, (int) bits.bits(heightBits) + 1);
        boolean frameIds = !reduced && bits.flag();
        int frameIdBits = frameIds ? (int) (bits.bits(4) + bits.bits(3)) + 3 : 0;
        bits.bits(3);
        int screenContentTools = SELECT;
        int integerMotion = SELECT;
        int orderHintBits = 0;
        if (!reduced) {
            bits.bits(4);
            boolean orderHint = bits.flag();
            if (orderHint) bits.bits(2);
            screenContentTools = bits.flag() ? SELECT : (int) bits.bits(1);
            if (screenContentTools > 0) integerMotion = bits.flag() ? SELECT : (int) bits.bits(1);
            if (orderHint) orderHintBits = (int) bits.bits(3) + 1;
        }
        return new Sequence(size, reduced, frameIds, frameIdBits, screenContentTools, integerMotion, orderHintBits, bits.flag());
    }

    /** Still images need neither timing nor layers; both would change what the frame header holds. */
    private static void operatingPoint(ByteWindow bits) {
        if (bits.flag()) throw new UncheckableAvifException("the image data has timing information");
        boolean displayDelay = bits.flag();
        if (bits.bits(5) != 0 || bits.bits(12) != 0) throw new UncheckableAvifException("the image data has several layers");
        if (bits.bits(5) > 7) bits.flag();
        if (displayDelay && bits.flag()) bits.bits(4);
    }

    /** Refuses every frame whose header can make it another size than the sequence header states. */
    private static void requireWholeKeyFrame(ByteWindow bits, Sequence sequence) {
        if (!sequence.reducedStill()) {
            if (bits.flag() || bits.bits(2) != KEY_FRAME || !bits.flag()) {
                throw new UncheckableAvifException("the image is no shown key frame");
            }
        }
        bits.flag();
        boolean screenContent = sequence.screenContentTools() == SELECT ? bits.flag() : sequence.screenContentTools() == 1;
        if (screenContent && sequence.integerMotion() == SELECT) bits.flag();
        if (sequence.frameIds()) bits.bits(sequence.frameIdBits());
        if (!sequence.reducedStill() && bits.flag()) throw new UncheckableAvifException("the frame states a size of its own");
        bits.bits(sequence.orderHintBits());
        if (sequence.superres() && bits.flag()) bits.bits(3);
        boolean renderSize = bits.flag();
        if (renderSize && !new Dimensions((int) bits.bits(16) + 1, (int) bits.bits(16) + 1).equals(sequence.size())) {
            throw new UncheckableAvifException("the frame states another display size");
        }
    }
}
