package org.ctc.sitegen.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class HeatGreyTest {

    @Test
    void givenEveryShade_whenColored_thenItsTextKeepsAaContrast() {
        assertThat(IntStream.rangeClosed(42, 230)).allSatisfy(grey -> assertThat(contrast(grey, new HeatGrey(grey).getCss().equals("st-light") ? 0 : 255))
                .as("grey " + grey).isGreaterThanOrEqualTo(4.5));
    }

    @Test
    void whenShaded_thenTheScaleRunsFromDarkToLightAndTheStylesheetHasItsTextColors() throws Exception {
        assertThat(HeatGrey.of(0).getStyle()).isEqualTo("--shade:rgb(42,42,42)");
        assertThat(HeatGrey.of(1).value()).isEqualTo(230);
        assertThat(Files.readString(Path.of("src/main/resources/static/site/css/style.css")))
                .contains(".st-heat .st-light { color: #000; }", ".st-heat .st-dark { color: var(--white); }");
    }

    private static double contrast(int ground, int text) {
        double light = luminance(Math.max(ground, text)), dark = luminance(Math.min(ground, text));
        return (light + .05) / (dark + .05);
    }

    private static double luminance(int grey) {
        double value = grey / 255.0;
        return value <= .03928 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }
}
