package org.ctc.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class AdminBrandFontTest {

    private static final String PRELOAD =
            "<link rel=\"preload\" th:href=\"@{/admin/fonts/ConthraxSb.woff2}\" as=\"font\" type=\"font/woff2\" crossorigin>";

    @Test
    void whenAPageLoads_thenTheBrandFontIsPreloadedAndNeverDrawnInTheFallbackFirst() throws IOException {
        // when
        var css = read("static/admin/css/admin.css");

        // then
        assertThat(css.substring(0, css.indexOf('}')))
                .as("the brand waits for Conthrax instead of swapping from the system font on every navigation")
                .contains("font-display: block;");
        assertThat(read("templates/admin/layout.html")).as("the admin layout fetches the brand font with its CSS")
                .contains(PRELOAD);
        assertThat(read("templates/error.html")).as("the error page fetches the brand font with its CSS")
                .contains(PRELOAD);
    }

    private static String read(String path) throws IOException {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }
}
