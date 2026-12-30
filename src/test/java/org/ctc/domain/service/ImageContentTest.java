package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import org.ctc.domain.service.ImageContent.Dimensions;
import org.ctc.domain.service.ImageContent.Format;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Test;

class ImageContentTest {

    @Test
    void givenEverySupportedHeader_whenReadingTheSize_thenReturnWidthAndHeight() {
        // when / then
        assertThat(ImageContent.dimensions(TestImages.png(1920, 1080))).isEqualTo(new Dimensions(1920, 1080));
        assertThat(ImageContent.dimensions(TestImages.jpeg(3840, 2160))).as("skips APP0 before the frame").isEqualTo(new Dimensions(3840, 2160));
        assertThat(ImageContent.dimensions(TestImages.webpExtended(2048, 1152))).isEqualTo(new Dimensions(2048, 1152));
        assertThat(ImageContent.dimensions(TestImages.webpLossless(640, 360))).isEqualTo(new Dimensions(640, 360));
        assertThat(ImageContent.dimensions(TestImages.webpLossy(800, 450))).isEqualTo(new Dimensions(800, 450));
    }

    @Test
    void givenLeadingBytes_whenDetecting_thenNameTheFormatOrNothing() {
        // when / then
        assertThat(ImageContent.detect(TestImages.png(1, 1))).isEqualTo(Format.PNG);
        assertThat(ImageContent.detect(TestImages.jpeg(1, 1))).isEqualTo(Format.JPEG);
        assertThat(ImageContent.detect(TestImages.webpLossy(1, 1))).isEqualTo(Format.WEBP);
        assertThat(ImageContent.detect("GIF89a".getBytes())).isNull();
        assertThat(ImageContent.detect(new byte[0])).isNull();
    }

    @Test
    void givenTruncatedOrForeignData_whenReadingTheSize_thenRejectIt() {
        // when / then
        assertThatThrownBy(() -> ImageContent.dimensions(Arrays.copyOf(TestImages.png(10, 10), 20)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("The image size could not be read");
        assertThatThrownBy(() -> ImageContent.dimensions(Arrays.copyOf(TestImages.jpeg(10, 10), 8)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("The image size could not be read");
        assertThatThrownBy(() -> ImageContent.dimensions(TestImages.png(0, 10)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("The image size could not be read");
        assertThatThrownBy(() -> ImageContent.dimensions("GIF89a........".getBytes()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Only PNG, JPEG, WebP and AVIF images are supported");
    }

    @Test
    void givenAvif_whenDetecting_thenFormatAndSizeAreRead() {
        for (String name : new String[] {"opaque.avif", "alpha.avif"}) {
            // given
            byte[] data = TestImages.fixture(name);

            // when
            var format = ImageContent.detect(data);

            // then
            assertThat(format).as(name).isEqualTo(Format.AVIF);
            assertThat(ImageContent.dimensions(data)).as(name).isEqualTo(new Dimensions(64, 48));
        }
    }

    @Test
    void givenAvifBrands_whenDetecting_thenOnlyAvifBrandsCount() {
        // given
        byte[] sequence = TestImages.ftyp("avis");
        byte[] compatibleOnly = TestImages.ftyp("mif1", "miaf", "avif");
        byte[] heic = TestImages.ftyp("heic", "mif1");
        byte[] brandAfterTheBox = TestImages.concat(TestImages.ftyp("isom"), "avif".getBytes());

        // when / then
        assertThat(ImageContent.detect(sequence)).isEqualTo(Format.AVIF);
        assertThat(ImageContent.detect(compatibleOnly)).isEqualTo(Format.AVIF);
        assertThat(ImageContent.detect(heic)).isNull();
        assertThat(ImageContent.detect(brandAfterTheBox)).isNull();
        assertThat(ImageContent.detect(Arrays.copyOf(sequence, 10))).isNull();
    }

    @Test
    void givenAvifWithThumbnailSize_whenReadingDimensions_thenTheLargestCounts() {
        // given
        byte[] data = TestImages.concat(TestImages.ftyp("avif"),
                TestImages.ispe(160, 90), TestImages.ispe(1920, 1080), TestImages.ispe(320, 180));

        // when
        var size = ImageContent.dimensions(data);

        // then
        assertThat(size).isEqualTo(new Dimensions(1920, 1080));
    }

    @Test
    void givenSizeMarkerInsideOtherData_whenReadingDimensions_thenOnlyRealSizeBoxesCount() {
        // given
        byte[] stray = TestImages.ispe(9000, 9000);
        stray[3] = 24;
        byte[] data = TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(64, 48), stray);

        // when
        var size = ImageContent.dimensions(data);

        // then
        assertThat(size).as("a size box is always 20 bytes long").isEqualTo(new Dimensions(64, 48));
    }

    @Test
    void givenTruncatedAvif_whenReadingDimensions_thenRejected() {
        // given
        byte[] header = TestImages.ftyp("avif");
        byte[] data = TestImages.concat(header, TestImages.ispe(64, 48));

        // when / then
        for (int length : new int[] {header.length, data.length - 1}) {
            assertThatThrownBy(() -> ImageContent.dimensions(Arrays.copyOf(data, length)))
                    .as("cut to %d bytes", length)
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("The image size could not be read");
        }
    }

    @Test
    void givenEachFormat_whenAskedForMediaType_thenItIsTheStandardOne() {
        // when / then
        assertThat(Format.PNG.mediaType()).isEqualTo("image/png");
        assertThat(Format.JPEG.mediaType()).isEqualTo("image/jpeg");
        assertThat(Format.WEBP.mediaType()).isEqualTo("image/webp");
        assertThat(Format.AVIF.mediaType()).isEqualTo("image/avif");
    }

    @Test
    void givenEachFormat_whenItsExtensionIsReadBack_thenItNamesTheFormat() {
        // when / then
        assertThat(Format.AVIF.extension()).isEqualTo(".avif");
        for (var format : Format.values()) {
            assertThat(Format.ofFilename("logo" + format.extension())).isEqualTo(format);
        }
    }

    @Test
    void givenPng_whenAskedForAnimation_thenOnlyAnAnimationChunkBeforeTheImageDataCounts() {
        // given
        byte[] still = TestImages.png(64, 48);
        byte[] afterTheData = TestImages.concat(TestImages.chunk("IDAT", new byte[4]), TestImages.chunk("acTL", new byte[8]));
        byte[] insideText = TestImages.chunk("tEXt", "acTL".getBytes());
        byte[] negativeLength = {-1, -1, -1, -1, 't', 'E', 'X', 't', 0, 0, 0, 0};

        // when / then
        assertThat(ImageContent.isAnimatedPng(TestImages.animated(still))).isTrue();
        for (byte[] rest : new byte[][] {{}, afterTheData, insideText, negativeLength}) {
            assertThat(ImageContent.isAnimatedPng(TestImages.concat(still, new byte[4], rest))).isFalse();
        }
        assertThat(ImageContent.isAnimatedPng(TestImages.fixture("animated.webp"))).isFalse();
    }

    @Test
    void givenReservedMarkerWithLengthInsideScanData_whenCountingScans_thenTheScansBehindItCount() {
        // given
        byte[] picture = TestImages.jpegWithScans(150);
        for (int marker : new int[] {0x02, 0xBF}) {
            byte[] jump = {(byte) 0xFF, (byte) marker, 0x7F, 0x7F};
            byte[] scan = {(byte) 0xFF, (byte) 0xDA, 0, 8, 1, 1, 0, 0, 63, 0, 0x12};

            // when
            int scans = ImageContent.jpegScans(TestImages.concat(Arrays.copyOf(picture, 15), scan, jump, Arrays.copyOfRange(picture, 15, picture.length)));

            // then
            assertThat(scans).as("marker %x", marker).isEqualTo(151);
        }
    }

    @Test
    void givenJpeg_whenCountingScans_thenOnlyMarkersOutsideOfSegmentsAndBeforeTheEndCount() {
        // given
        byte[] scan = {(byte) 0xFF, (byte) 0xDA, 0, 2, 1};
        byte[] start = {(byte) 0xFF, (byte) 0xD8};
        byte[] thumbnail = {(byte) 0xFF, (byte) 0xE1, 0, 7, (byte) 0xFF, (byte) 0xDA, 0, 2, 1};
        byte[] garbage = {1, 2, 3, (byte) 0xFF, (byte) 0xFF};
        byte[] end = {(byte) 0xFF, (byte) 0xD9};

        // when / then
        assertThat(ImageContent.jpegScans(TestImages.jpegWithScans(3))).isEqualTo(3);
        assertThat(ImageContent.jpegScans(TestImages.concat(start, thumbnail, scan))).as("a scan inside a segment").isEqualTo(1);
        assertThat(ImageContent.jpegScans(TestImages.concat(start, scan, garbage, scan))).as("bytes a decoder skips").isEqualTo(2);
        assertThat(ImageContent.jpegScans(TestImages.concat(start, scan, end, scan))).as("data behind the end").isEqualTo(1);
        assertThat(ImageContent.jpegScans(TestImages.concat(start, new byte[] {(byte) 0xFF, (byte) 0xDA}))).as("cut in a scan").isEqualTo(1);
        byte[] tablesOnly = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9};
        assertThat(ImageContent.jpegScans(TestImages.concat(tablesOnly, TestImages.jpegWithScans(101))))
                .as("a first image without a frame, which decoders skip").isEqualTo(101);
        assertThat(ImageContent.jpegScans(TestImages.png(1, 1))).isZero();
    }
}
