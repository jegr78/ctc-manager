package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SitePropertiesCalendarTest {

    private static final String ICS = "https://calendar.google.com/calendar/ical/communityteamcup%40gmail.com/public/basic.ics";

    @Test
    void givenNullUrl_whenIsActive_thenFalse() {
        // given
        var calendar = new SiteProperties.Calendar();

        // when / then
        assertThat(calendar.isActive()).as("null URL is inactive").isFalse();
    }

    @Test
    void givenBlankUrl_whenIsActive_thenFalse() {
        // given
        var calendar = new SiteProperties.Calendar();
        calendar.setIcsUrl("  ");

        // when / then
        assertThat(calendar.isActive()).as("blank URL is inactive").isFalse();
    }

    @Test
    void givenDisabled_whenIsActive_thenFalse() {
        // given
        var calendar = new SiteProperties.Calendar();
        calendar.setIcsUrl(ICS);
        calendar.setEnabled(false);

        // when / then
        assertThat(calendar.isActive()).as("disabled calendar is inactive").isFalse();
    }

    @Test
    void givenEnabledWithUrl_whenIsActive_thenTrue() {
        // given
        var calendar = new SiteProperties.Calendar();
        calendar.setIcsUrl(ICS);

        // when / then
        assertThat(calendar.isActive()).as("enabled calendar with URL is active").isTrue();
    }

    @Test
    void givenHttpsUrl_whenWebcalUrl_thenSchemeReplacedAndEscapesKept() {
        // given
        var calendar = new SiteProperties.Calendar();
        calendar.setIcsUrl(ICS);

        // when / then
        assertThat(calendar.webcalUrl())
                .isEqualTo("webcal://calendar.google.com/calendar/ical/communityteamcup%40gmail.com/public/basic.ics");
    }

    @Test
    void givenUrlWithoutScheme_whenIsActive_thenFalse() {
        // given
        var calendar = new SiteProperties.Calendar();
        calendar.setIcsUrl("calendar.google.com/basic.ics");

        // when / then
        assertThat(calendar.isActive()).as("URL without a scheme is inactive").isFalse();
    }

    @Test
    void givenNonHttpScheme_whenIsActive_thenFalse() {
        // given
        var calendar = new SiteProperties.Calendar();
        calendar.setIcsUrl("ftp://x");

        // when / then
        assertThat(calendar.isActive()).as("non-http scheme is inactive").isFalse();
    }

    @Test
    void givenUppercaseHttpsScheme_whenIsActive_thenTrueAndWebcalMapped() {
        // given
        var calendar = new SiteProperties.Calendar();
        calendar.setIcsUrl("HTTPS://example.org/a.ics");

        // when / then
        assertThat(calendar.isActive()).as("scheme check ignores case").isTrue();
        assertThat(calendar.webcalUrl()).isEqualTo("webcal://example.org/a.ics");
    }
}
