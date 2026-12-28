package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.ctc.testsupport.TestAvif.FRAME;
import static org.ctc.testsupport.TestAvif.FRAME_HEADER;
import static org.ctc.testsupport.TestAvif.ONE_POINT;
import static org.ctc.testsupport.TestAvif.SEQUENCE_HEADER;
import static org.ctc.testsupport.TestAvif.TILE_GROUP;
import static org.ctc.testsupport.TestAvif.bits;
import static org.ctc.testsupport.TestAvif.box;
import static org.ctc.testsupport.TestAvif.configuration;
import static org.ctc.testsupport.TestAvif.fullPicture;
import static org.ctc.testsupport.TestAvif.fullSequence;
import static org.ctc.testsupport.TestAvif.grid;
import static org.ctc.testsupport.TestAvif.picture;
import static org.ctc.testsupport.TestAvif.sequence;
import static org.ctc.testsupport.TestAvif.still;
import static org.ctc.testsupport.TestAvif.unit;
import static org.ctc.testsupport.TestImages.concat;
import static org.ctc.testsupport.TestImages.ispe;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.service.AvifGuard.Pictures;
import org.ctc.testsupport.TestAvif;
import org.ctc.testsupport.TestAvif.Item;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class AvifGuardTest {

    private static final String SHOWN_KEY_FRAME = "0 00 1 0 0 0 0";

    @ParameterizedTest
    @CsvSource({"libaom-8bit-420,1", "libaom-8bit-422,1", "libaom-8bit-444,1", "libaom-10bit-420,1", "libaom-10bit-422,1", "libaom-10bit-444,1",
            "libaom-12bit-420,1", "libaom-12bit-422,1", "libaom-12bit-444,1", "libaom-alpha,2", "libaom-premultiplied,2", "libaom-two-images,3"})
    void givenFileOfTheCommonEncoder_whenInspecting_thenEveryPictureIsMeasured(String name, int pictures) {
        // when / then
        assertThat(AvifGuard.inspect(real(name))).isEqualTo(new Pictures(97, 61, 97 * 61, 97L * 61 * pictures));
    }

    @Test
    void givenFilesOfOtherEncodersAndLayouts_whenInspecting_thenTheyAreMeasured() {
        // when / then
        assertThat(AvifGuard.inspect(real("svt-8bit"))).isEqualTo(new Pictures(98, 62, 98 * 62, 98 * 62));
        assertThat(AvifGuard.inspect(real("svt-10bit"))).isEqualTo(new Pictures(98, 62, 98 * 62, 98 * 62));
        assertThat(AvifGuard.inspect(real("apple-alpha"))).isEqualTo(new Pictures(98, 62, 98 * 62, 2 * 98 * 62));
        assertThat(AvifGuard.inspect(real("libaom-thumbnail"))).isEqualTo(new Pictures(97, 61, 97 * 61, 2 * (97 * 61 + 32 * 20)));
        assertThat(AvifGuard.inspect(real("libaom-grid"))).as("two tiles of 64x64 pixels with transparency")
                .isEqualTo(new Pictures(98, 64, 2 * 64 * 64, 4 * 64 * 64));
        assertThat(AvifGuard.inspect(TestImages.fixture("alpha.avif"))).isEqualTo(new Pictures(64, 48, 64 * 48, 2 * 64 * 48));
    }

    @ParameterizedTest
    @ValueSource(strings = {"libaom-8bit-420", "libaom-alpha", "libaom-grid", "libaom-thumbnail", "svt-8bit", "apple-alpha"})
    void givenFileCutAtAnyByte_whenInspecting_thenItIsRefused(String name) {
        // given
        byte[] file = real(name);

        // when / then
        for (int length = 0; length < file.length; length++) {
            byte[] cut = Arrays.copyOf(file, length);
            assertThatThrownBy(() -> AvifGuard.inspect(cut)).as("%s cut to %d bytes", name, length).isInstanceOf(UncheckableAvifException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"libaom-alpha", "libaom-grid", "svt-8bit", "apple-alpha"})
    void givenFileWithAnyByteChanged_whenInspecting_thenItIsMeasuredOrRefusedInOrder(String name) {
        // given
        byte[] file = real(name);

        // when / then
        for (int position = 0; position < file.length; position++) {
            for (int change : new int[] {0x01, 0x80, 0x7F, 0xFF}) {
                byte[] changed = file.clone();
                changed[position] ^= (byte) change;
                try {
                    AvifGuard.inspect(changed);
                } catch (UncheckableAvifException | BusinessRuleException refused) {
                    assertThat(refused).hasMessageNotContaining("null");
                }
            }
        }
    }

    static Stream<Named<byte[]>> filesWithAnotherSize() {
        return Stream.of(
                Named.of("frame larger than stated", TestAvif.with(picture(64, 48, 16_000, 16_000)).build()),
                Named.of("frame one pixel larger", TestAvif.with(picture(64, 48, 64, 49)).build()),
                Named.of("frame smaller than stated", TestAvif.with(picture(64, 48, 32, 48)).build()),
                Named.of("transparency larger than stated", TestAvif.with(picture(64, 48, 64, 48), picture(64, 48, 16_000, 16_000)).build()),
                Named.of("tile larger than stated", TestAvif.with(grid(64, 48, 1, 1, 64, 48), picture(64, 48, 16_000, 16_000)).tiles(1).build()),
                Named.of("grid with another size of its own", TestAvif.with(grid(64, 48, 1, 1, 640, 480), picture(64, 48, 64, 48)).tiles(1).build()),
                Named.of("full sequence header", TestAvif.with(picture(64, 48,
                        concat(unit(SEQUENCE_HEADER, fullSequence(16_000, 16_000, ONE_POINT, false)), unit(FRAME, bits(SHOWN_KEY_FRAME))))).build()),
                Named.of("stated size behind a 64-bit length", TestImages.avifWithHiddenSize(8000, 5001)));
    }

    @ParameterizedTest
    @MethodSource("filesWithAnotherSize")
    void givenPictureOfAnotherSizeThanStated_whenInspecting_thenRefusedForEverybody(byte[] file) {
        // when / then
        assertThatThrownBy(() -> AvifGuard.inspect(file)).isInstanceOf(BusinessRuleException.class)
                .hasMessage("The AVIF image holds a picture of another size than it states");
        assertThatThrownBy(() -> AvifGuard.requireStatedSize(file)).isInstanceOf(BusinessRuleException.class);
    }

    static Stream<Named<byte[]>> craftedButHonestFiles() {
        return Stream.of(
                Named.of("still header", TestAvif.with(picture(64, 48, 64, 48)).build()),
                Named.of("full header", TestAvif.with(picture(64, 48, fullPicture(ONE_POINT, SHOWN_KEY_FRAME))).build()),
                Named.of("equal display size", TestAvif.with(picture(64, 48,
                        fullPicture(ONE_POINT, "0 00 1 0 0 0 1 0000000000111111 0000000000101111"))).build()),
                Named.of("data in three parts", TestAvif.with(picture(64, 48, 64, 48)).extents(3).build()),
                Named.of("frame header and tiles apart", TestAvif.with(picture(64, 48, concat(unit(SEQUENCE_HEADER, sequence(64, 48)),
                        unit(FRAME_HEADER, new byte[4]), unit(TILE_GROUP, new byte[4]), unit(TILE_GROUP, new byte[4])))).build()),
                Named.of("equal copy in the configuration", TestAvif.with(new Item("av01", still(64, 48),
                        List.of(ispe(64, 48), configuration(unit(SEQUENCE_HEADER, sequence(64, 48)))))).build()));
    }

    @ParameterizedTest
    @MethodSource("craftedButHonestFiles")
    void givenHonestCraftedFile_whenInspecting_thenItIsMeasured(byte[] file) {
        // when / then
        assertThat(AvifGuard.inspect(file)).isEqualTo(new Pictures(64, 48, 64 * 48, 64 * 48));
    }

    static Stream<Named<byte[]>> unusualPictures() {
        byte[] header = unit(SEQUENCE_HEADER, sequence(64, 48));
        byte[] frame = unit(FRAME, new byte[8]);
        return Stream.of(
                Named.of("frame with a size of its own", fullPicture(ONE_POINT, "0 00 1 0 0 1 1111111111111111 1111111111111111")),
                Named.of("another display size", fullPicture(ONE_POINT, "0 00 1 0 0 0 1 1111111111111111 1111111111111111")),
                Named.of("two operating points", fullPicture("00001 000000000000 00000 000000000000 00000", SHOWN_KEY_FRAME)),
                Named.of("operating point with layers", fullPicture("00000 000100000011 00000", SHOWN_KEY_FRAME)),
                Named.of("frame shown again", fullPicture(ONE_POINT, "1 00 1 0 0 0 0")),
                Named.of("frame that is no key frame", fullPicture(ONE_POINT, "0 01 1 0 0 0 0")),
                Named.of("hidden frame", fullPicture(ONE_POINT, "0 00 0 0 0 0 0")),
                Named.of("timing information", concat(unit(SEQUENCE_HEADER, bits("000 0 0 1" + "0".repeat(120))), frame)),
                Named.of("two sequence headers", concat(header, unit(SEQUENCE_HEADER, sequence(16_000, 16_000)), frame)),
                Named.of("two frames", concat(header, frame, frame)),
                Named.of("frame and frame header", concat(header, frame, unit(FRAME_HEADER, new byte[8]))),
                Named.of("repeated frame header", concat(header, frame, unit(7, new byte[8]))),
                Named.of("tiles behind a whole frame", concat(header, frame, unit(TILE_GROUP, new byte[8]))),
                Named.of("tiles without a frame header", concat(header, unit(TILE_GROUP, new byte[8]))),
                Named.of("tile list", concat(header, unit(8, new byte[8]))),
                Named.of("frame before its sequence header", concat(frame, header)),
                Named.of("no frame", header),
                Named.of("no data unit", new byte[] {0}),
                Named.of("layer in the unit header", concat(header, new byte[] {FRAME << 3 | 4 | 2, 0x20, 4, 0, 0, 0, 0})),
                Named.of("reserved bit in the unit header", concat(header, new byte[] {FRAME << 3 | 2 | 1, 4, 0, 0, 0, 0})),
                Named.of("unit longer than the data", concat(header, new byte[] {FRAME << 3 | 2, 0x7F, 0})),
                Named.of("unit length without an end", concat(header, new byte[] {FRAME << 3 | 2, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1})),
                Named.of("sequence header cut within its size", concat(unit(SEQUENCE_HEADER, Arrays.copyOf(sequence(64, 48), 4)), frame)));
    }

    @ParameterizedTest
    @MethodSource("unusualPictures")
    void givenUnusualPictureData_whenInspecting_thenItCannotBeChecked(byte[] data) {
        // when / then
        assertUncheckable(TestAvif.with(picture(64, 48, data)).build());
        assertUncheckable(TestAvif.with(picture(64, 48, 64, 48), picture(64, 48, data)).build());
    }

    static Stream<Named<byte[]>> unusualFiles() {
        var honest = picture(64, 48, 64, 48);
        byte[] layers = box("a1op", new byte[1]);
        return Stream.of(
                Named.of("no bytes", new byte[0]),
                Named.of("another file", TestImages.png(64, 48)),
                Named.of("compact file", real("unsupported-mini")),
                Named.of("animation", TestImages.fixture("animated.avif")),
                Named.of("animation as a second brand", TestAvif.with(honest).brands("avifavis").build()),
                Named.of("track before the pictures", TestAvif.with(honest).beforeMeta(box("moov")).build()),
                Named.of("two stated sizes", TestAvif.with(new Item("av01", still(64, 48),
                        List.of(ispe(64, 48), ispe(16_000, 16_000), configuration()))).build()),
                Named.of("no stated size", TestAvif.with(new Item("av01", still(64, 48), List.of(configuration()))).build()),
                Named.of("negative stated size", TestAvif.with(picture(-1, 48, 64, 48)).build()),
                Named.of("stated size of zero", TestAvif.with(picture(0, 48, 64, 48)).build()),
                Named.of("no configuration", TestAvif.with(new Item("av01", still(64, 48), List.of(ispe(64, 48)))).build()),
                Named.of("another size in the configuration", TestAvif.with(new Item("av01", still(64, 48),
                        List.of(ispe(64, 48), configuration(unit(SEQUENCE_HEADER, sequence(16_000, 16_000)))))).build()),
                Named.of("layered picture", TestAvif.with(new Item("av01", still(64, 48), List.of(ispe(64, 48), configuration(), layers))).build()),
                Named.of("overlay", TestAvif.with(new Item("iovl", new byte[8], List.of(ispe(64, 48))), honest).tiles(1).build()),
                Named.of("tone map", TestAvif.with(honest, new Item("tmap", new byte[8], List.of(ispe(64, 48)))).build()),
                Named.of("main picture is metadata", TestAvif.with(new Item("Exif", new byte[8], List.of()), honest).build()),
                Named.of("grid without tiles", TestAvif.with(grid(64, 48, 1, 1, 64, 48), honest).build()),
                Named.of("grid with too few tiles", TestAvif.with(grid(64, 48, 1, 2, 64, 48), honest).tiles(1).build()),
                Named.of("grid of grids", TestAvif.with(grid(64, 48, 1, 1, 64, 48), grid(64, 48, 1, 1, 64, 48)).tiles(1).build()),
                Named.of("old item list", TestAvif.with(honest).itemEntryVersion(1).build()),
                Named.of("data built from other items", TestAvif.with(honest).constructionMethod(2).build()),
                Named.of("data in a missing box", TestAvif.with(honest).constructionMethod(1).build()),
                Named.of("data behind the end", TestAvif.with(honest).extraOffset(100_000).build()),
                Named.of("data offset near the largest number", TestAvif.with(honest).extraOffset(Long.MAX_VALUE - 100).build()),
                Named.of("negative data offset", TestAvif.with(honest).extraOffset(Long.MIN_VALUE).build()),
                Named.of("part without a length", TestAvif.with(honest).extents(100).build()));
    }

    @ParameterizedTest
    @MethodSource("unusualFiles")
    void givenUnusualFile_whenInspecting_thenItCannotBeChecked(byte[] file) {
        // when / then
        assertUncheckable(file);
    }

    @Test
    void givenPicturesThatShareTheirData_whenInspecting_thenTheBytesToReadAreLimited() {
        // given
        byte[] threeMegabytesOfPadding = concat(new byte[] {15 << 3 | 2, (byte) 0x80, (byte) 0x80, (byte) 0xC0, 1}, new byte[3 * 1024 * 1024]);
        var picture = picture(64, 48, concat(threeMegabytesOfPadding, still(64, 48)));

        // when / then
        assertThat(AvifGuard.inspect(TestAvif.with(picture, picture, picture).sharedData().build()).totalArea()).isEqualTo(3 * 64 * 48);
        assertUncheckable(TestAvif.with(picture, picture, picture, picture).sharedData().build());
    }

    @Test
    void givenMoreThanAThousandItems_whenInspecting_thenItCannotBeChecked() {
        // when / then
        assertUncheckable(TestAvif.with(Stream.generate(() -> picture(64, 48, 64, 48)).limit(1025).toArray(Item[]::new)).build());
    }

    private static void assertUncheckable(byte[] file) {
        assertThatThrownBy(() -> AvifGuard.inspect(file)).isInstanceOf(UncheckableAvifException.class);
        assertThatCode(() -> AvifGuard.requireStatedSize(file)).as("the administration may upload what cannot be checked").doesNotThrowAnyException();
    }

    private static byte[] real(String name) {
        return TestImages.fixture("avif/" + name + ".avif");
    }
}
