package org.ctc.signup.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Season;
import org.ctc.domain.service.TeamSignupService;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;

class SignupPreviewTest {

    private static final String PAGE = "<main><section id=\"signup\" class=\"signup\" data-signup-url=\"https://app.example.test/signup\"></section></main>";

    private final TeamSignupService signups = mock(TeamSignupService.class);
    private final SignupPreview preview = new SignupPreview(signups, new ObjectMapper());

    @Test
    void givenOpenSeason_whenPreviewing_thenThePageCarriesItsStateEscaped() throws IOException {
        // given
        var season = new Season();
        season.setName("\"><script>Test</script>");
        season.setRulebookUrl("https://docs.example.test/rules?a=1&b=2");
        when(signups.openSeason()).thenReturn(Optional.of(season));

        // when
        var page = Jsoup.parse(shown(PAGE));

        // then
        var state = new ObjectMapper().readTree(page.selectFirst("#signup").attr("data-preview-state"));
        assertThat(state.path("open").asBoolean()).isTrue();
        assertThat(state.path("season").asText()).isEqualTo(season.title());
        assertThat(state.path("rulebook").asText()).isEqualTo(season.getRulebookUrl());
        assertThat(page.select("script")).isEmpty();
    }

    @Test
    void givenRunningRestore_whenPreviewing_thenThePageStaysAsItIs() throws IOException {
        // given
        when(signups.openSeason()).thenThrow(new BusinessRuleException("busy"));

        // when / then
        assertThat(shown(PAGE)).isEqualTo(PAGE);
    }

    private String shown(String page) throws IOException {
        var resource = new ByteArrayResource(page.getBytes(StandardCharsets.UTF_8)) {
            @Override public String getFilename() { return "signup.html"; }
        };
        var shown = preview.withState(resource);
        assertThat(shown.getFilename()).isEqualTo("signup.html");
        return shown.getContentAsString(StandardCharsets.UTF_8);
    }
}
