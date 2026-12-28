package org.ctc.racecast.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RacecastErrorResolverTest {

    private final RacecastErrorResolver resolver = new RacecastErrorResolver(new ObjectMapper());

    @ParameterizedTest
    @ValueSource(strings = {"/racecast/v1/event", "/%72acecast/v1/event", "/racecast%2Fv1", "//racecast/v1", "/racecast;x=1/v1", "/racecast/%zz", "/racecast"})
    void givenAddressOfTheService_whenItFails_thenTheContractAnswersHoweverItIsWritten(String uri) throws Exception {
        // given
        var response = new MockHttpServletResponse();

        // when
        var view = resolver.resolveException(new MockHttpServletRequest("GET", uri), response, null, new IllegalStateException("inner detail"));

        // then
        assertThat(view).isNotNull();
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentAsString()).contains("\"error\":\"internal error\"").doesNotContain("inner detail");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/racecast", "/racecasts/v1", "/%72acecasts"})
    void givenOtherAddress_whenItFails_thenItIsLeftToTheOthers(String uri) {
        // when / then
        assertThat(resolver.resolveException(new MockHttpServletRequest("GET", uri), new MockHttpServletResponse(), null, new IllegalStateException())).isNull();
    }
}
