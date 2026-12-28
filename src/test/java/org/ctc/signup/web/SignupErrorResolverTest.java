package org.ctc.signup.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;
import org.ctc.domain.service.SignupRequest.Person;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@ExtendWith(OutputCaptureExtension.class)
class SignupErrorResolverTest {

    private static final Instant START = Instant.parse("2026-12-28T20:00:00Z");
    private static final String PERSON = "Private Name";

    private final Clock clock = mock(Clock.class);
    private final SignupErrorResolver resolver = new SignupErrorResolver(new SignupFailureLog(clock));

    @BeforeEach
    void startClock() {
        when(clock.instant()).thenReturn(START);
    }

    @ParameterizedTest
    @CsvSource({"INVALID,400", "CLOSED,409", "DUPLICATE,409", "OVERLOOKED_MATCH,409", "FULL,503", "BUSY,503"})
    void givenRejectedSignup_whenResolving_thenTheReasonDecidesTheStatus(Reason reason, int status) throws Exception {
        // when
        var response = resolve("/signup", new SignupRejectedException(reason, "name", "Say \"why\"."));

        // then
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getContentAsString()).isEqualTo("{\"field\":\"name\",\"message\":\"Say \\\"why\\\".\"}");
    }

    static Stream<Arguments> requestsTheServerCannotRead() {
        return Stream.of(
                Arguments.of(new HttpMessageNotReadableException(PERSON, new MockHttpInputMessage(new byte[0])), 400, "The signup could not be read."),
                Arguments.of(new MissingServletRequestPartException("signup"), 400, "The signup could not be read."),
                Arguments.of(new MultipartException(PERSON), 400, "The signup could not be read."),
                Arguments.of(new MaxUploadSizeExceededException(1), 413, "The signup is larger than 3 MB."),
                Arguments.of(new HttpRequestMethodNotSupportedException("PUT"), 405, "Method Not Allowed"),
                Arguments.of(new NoResourceFoundException(HttpMethod.GET, "/signup/x", "signup/x"), 404, "Not Found"));
    }

    @ParameterizedTest
    @MethodSource("requestsTheServerCannotRead")
    void givenUnusableRequest_whenResolving_thenAnswerAndLogQuoteNothing(Exception failure, int status, String message, CapturedOutput output)
            throws Exception {
        // when
        var response = resolve("/signup", failure);

        // then
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentAsString()).isEqualTo("{\"message\":\"" + message + "\"}");
        assertThat(output.getAll()).doesNotContain(PERSON);
    }

    static Stream<Exception> failuresOfTheServer() {
        return Stream.of(new UncheckedIOException("The logo of " + PERSON, new IOException(PERSON)),
                new IllegalStateException("outer " + PERSON, new IllegalArgumentException(PERSON)));
    }

    @ParameterizedTest
    @MethodSource("failuresOfTheServer")
    void givenFailureOfTheServer_whenResolving_thenGenericAnswerAndALogWithoutMessages(Exception failure, CapturedOutput output) throws Exception {
        // when
        var response = resolve("/signup", failure);

        // then
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentAsString())
                .isEqualTo("{\"message\":\"The signup could not be processed. Please try again later.\"}");
        assertThat(output.getAll()).as("the operator sees the types and the place")
                .contains(failure.getClass().getName(), failure.getCause().getClass().getName(), "at org.ctc.signup.web.SignupErrorResolverTest")
                .doesNotContain(PERSON);
    }

    @Test
    void givenRepeatedFailure_whenResolving_thenItsKindIsLoggedOnceInTenMinutesWithTheNumberOfTheOthers(CapturedOutput output) {
        // when
        for (int i = 0; i < 50; i++) resolve("/signup", new IllegalStateException("disk " + i));
        resolve("/signup", new IllegalArgumentException("other"));

        // then
        assertThat(output.getAll()).containsOnlyOnce("java.lang.IllegalStateException: java.lang.IllegalStateException")
                .containsOnlyOnce("java.lang.IllegalStateException: java.lang.IllegalArgumentException").doesNotContain("49 failures");

        // when
        when(clock.instant()).thenReturn(START.plus(Duration.ofMinutes(10)));
        resolve("/signup", new IllegalStateException("disk"));

        // then
        assertThat(output.getAll()).contains("49 failures of this kind were left out before");
    }

    @Test
    void givenRequestOutsideTheSignups_whenResolving_thenItIsLeftToTheOthers() throws Exception {
        // given
        var request = new MockHttpServletRequest("GET", "/signups");

        // when / then
        assertThat(resolver.resolveException(request, new MockHttpServletResponse(), null, new IllegalStateException())).isNull();
    }

    @Test
    void givenForm_whenPrinted_thenNobodyIsNamed() {
        // given
        var form = new SignupForm("Team", "T", null, null, null, List.of(new Person(null, PERSON, PERSON)), null);

        // when / then
        assertThat(form.toString() + form.toRequest()).doesNotContain(PERSON);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "none", value = {"https://jegr78.github.io/ctc-manager,https://jegr78.github.io", "https://Site.Example:8443/a/b,https://site.example:8443",
            "none,none", "no address,none", "/only/a/path,none"})
    void givenWebsiteAddress_whenReadingItsOrigin_thenPathAndUnusableAddressesAreLeftOut(String website, String origin) {
        // when / then
        assertThat(SignupWebConfig.websiteOrigin(website)).isEqualTo(origin == null ? List.of() : List.of(origin));
    }

    private MockHttpServletResponse resolve(String path, Exception failure) {
        var response = new MockHttpServletResponse();
        assertThat(resolver.resolveException(new MockHttpServletRequest("POST", path), response, null, failure)).isNotNull();
        return response;
    }
}
