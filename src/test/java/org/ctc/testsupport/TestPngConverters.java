package org.ctc.testsupport;

import java.util.function.UnaryOperator;
import org.ctc.domain.service.PngConverter;

/** Converters that need no browser, for tests of the code that calls {@code toPng}. */
public final class TestPngConverters {
    private TestPngConverters() { }

    public static PngConverter toPng(UnaryOperator<byte[]> conversion) {
        return new PngConverter() {
            @Override
            public byte[] toPng(byte[] image) {
                return conversion.apply(image);
            }

            @Override
            public byte[] reencode(byte[] image, int maxSide, int maxResultSide) {
                throw new UnsupportedOperationException("This converter only knows toPng");
            }
        };
    }
}
