package org.ctc.publicweb;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ForwardedHeaderFilter;

class PublicAreaTest {

    @ParameterizedTest
    @ValueSource(strings = {"/live", "/live/", "/live/token", "/%6Cive/token", "/%6c%69%76%65", "/live;x=1", "/%6Cive;x=1/token", "/live%2Fx", "/live%2fx",
            "//live/x", "///%6Cive/x", "/live/%", "/live/%zz", "/%6Cive/%c3%28", "/live/../admin", "/admin/../live", "/../live/x", "/../../%6Cive", "/%2e%2e/live", "/x/../../live"})
    void givenAddressOfTheLivePage_whenAsking_thenItIsCoveredHoweverItIsWritten(String uri) {
        // when / then
        assertThat(PublicArea.LIVE.covers(new MockHttpServletRequest("GET", uri))).isTrue();
        assertThat(errorView(uri)).as("an error dispatch").isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/signup", "/signup/state", "/%73ignup", "/signup;x=1", "/signup%2Fstate", "//signup", "/signup/%zz"})
    void givenAddressOfTheSignups_whenAsking_thenItIsCovered(String uri) {
        // when / then
        assertThat(PublicArea.SIGNUP.covers(new MockHttpServletRequest("GET", uri))).isTrue();
        assertThat(PublicArea.LIVE.covers(new MockHttpServletRequest("GET", uri))).isFalse();
        assertThat(errorView(uri)).isNotNull();
    }

    @ParameterizedTest
    @CsvSource({"POST,/signup,true", "POST,/%73ignup,true", "POST,/signup;x=1,true", "POST,/x/../signup,true", "GET,/signup,false", "PUT,/signup,false",
            "GET,/signup/state,false", "POST,/signup/state,false", "POST,/signup/,false", "POST,/signup%2Fstate,false", "POST,/live,false", "post,/signup,false"})
    void givenRequestToAPublicArea_whenItHasABody_thenOnlyASignupMay(String method, String uri, boolean accepted) {
        // when / then
        assertThat(PublicArea.acceptsBody(new MockHttpServletRequest(method, uri))).isEqualTo(accepted);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/", "/admin/live", "/lively", "/%6Cively", "/admin/races/x/live", "/%", "/admin/%zz", "/admin;/live", "/%256Cive", "/LIVE", "/..", "/../admin", "*"})
    void givenOtherAddress_whenAsking_thenItIsNotCovered(String uri) {
        // when / then
        assertThat(PublicArea.any(new MockHttpServletRequest("GET", uri))).isFalse();
        assertThat(errorView(uri)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/a%20b", "/a;b", "/a//b", "/admin%20x", "/live", "/"})
    void givenPrefixInAForwardedHeader_whenAsking_thenTheAddressOfTheClientDecides(String prefix) throws Exception {
        // given
        var live = forwarded("/live/token", prefix);
        var admin = forwarded("/admin/teams", prefix);

        // when / then
        assertThat(PublicArea.LIVE.covers(live)).isTrue();
        assertThat(PublicArea.any(live, "/live/token")).isTrue();
        assertThat(PublicArea.any(admin)).isFalse();
    }

    private static HttpServletRequest forwarded(String uri, String prefix) throws Exception {
        var request = new MockHttpServletRequest("GET", uri);
        request.addHeader("X-Forwarded-Prefix", prefix);
        var rewritten = new AtomicReference<HttpServletRequest>();
        new ForwardedHeaderFilter().doFilter(request, new MockHttpServletResponse(), (outer, response) -> rewritten.set((HttpServletRequest) outer));
        return rewritten.get();
    }

    private static Object errorView(String uri) {
        var request = new MockHttpServletRequest("GET", "/error");
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, uri);
        return new PublicErrorViewResolver().resolveErrorView(request, HttpStatus.INTERNAL_SERVER_ERROR, Map.of());
    }
}
