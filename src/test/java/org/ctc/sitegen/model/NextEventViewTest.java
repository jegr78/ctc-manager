package org.ctc.sitegen.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.ctc.sitegen.calendar.CalendarOccurrence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class NextEventViewTest {

    private static final Instant NOW = Instant.parse("2027-01-31T21:00:00Z");

    @Test
    void givenEndedRunningAndLaterEvents_whenBuilding_thenTheRunningOneIsShownAndTheEndedOneLeftOut() {
        // given
        var occurrences = List.of(timed("Ended", "2027-01-31T19:30:00Z", "2027-01-31T21:00:00Z"),
                timed("Running", "2027-01-31T20:30:00Z", "2027-01-31T22:00:00Z"),
                timed("Later", "2027-02-01T20:30:00Z", "2027-02-01T22:00:00Z"));

        // when
        var view = NextEventView.of(occurrences, NOW);

        // then
        assertThat(view.shown()).isEqualTo(new NextEventView.Shown("2027-01-31T20:30:00Z", "31", "Jan", "Running", "Sunday, 31 January 2027, 20:30 UTC"));
        assertThat(view.ended()).isFalse();
        assertThat(view.events()).extracting(NextEventView.Event::title).containsExactly("Running", "Later");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            2027-03-19 | 2027-03-20 | Friday, 19 March 2027
            2027-03-19 | 2027-03-22 | Fri 19 – Sun 21 March 2027
            2027-04-30 | 2027-05-03 | Fri 30 April – Sun 2 May 2027
            2027-12-31 | 2028-01-02 | Fri 31 December 2027 – Sat 1 January 2028
            """)
    void givenAnAllDayEvent_whenBuilding_thenItsTextNamesTheDaysAndNoTime(String start, String end, String expected) {
        // when
        var view = NextEventView.of(List.of(allDay("Match Day 1", start, end)), NOW);

        // then
        assertThat(view.shown().time()).isEqualTo(expected);
        assertThat(view.shown().datetime()).isEqualTo(start);
        assertThat(view.events()).containsExactly(new NextEventView.Event(true, start, end, "Match Day 1"));
    }

    @Test
    void givenAnAllDayEventEndedOnlyInUtc_whenBuilding_thenItIsCarriedForVisitorsFurtherWest() {
        // given
        var occurrences = List.of(allDay("Match Day 1", "2027-03-19", "2027-03-22"));

        // when
        var view = NextEventView.of(occurrences, Instant.parse("2027-03-22T11:59:00Z"));

        // then
        assertThat(view.ended()).as("hidden without JavaScript").isTrue();
        assertThat(view.events()).as("carried events").hasSize(1);
        assertThat(NextEventView.of(occurrences, Instant.parse("2027-03-22T12:00:00Z"))).as("ended everywhere").isNull();
    }

    @Test
    void givenAnAllDayEventEndedInUtcAndALaterOne_whenBuilding_thenTheLaterOneIsShownAndBothAreCarried() {
        // given
        var occurrences = List.of(allDay("Match Day 1", "2027-03-19", "2027-03-22"), allDay("Match Day 2", "2027-04-02", "2027-04-05"));

        // when
        var view = NextEventView.of(occurrences, Instant.parse("2027-03-22T01:00:00Z"));

        // then
        assertThat(view.shown().title()).isEqualTo("Match Day 2");
        assertThat(view.ended()).isFalse();
        assertThat(view.events()).hasSize(2);
    }

    @Test
    void givenAnEventWithoutTitle_whenBuilding_thenItHasThePlaceholderOfTheCalendar() {
        // when
        var view = NextEventView.of(List.of(timed(null, "2027-02-01T20:30:00Z", "2027-02-01T22:00:00Z")), NOW);

        // then
        assertThat(view.shown().title()).isEqualTo("Untitled event");
        assertThat(view.events().getFirst().title()).isEqualTo("Untitled event");
    }

    @Test
    void givenATimedEventEndingOnAnotherUtcDay_whenBuilding_thenItsTextNamesTheEnd() {
        // when
        var view = NextEventView.of(List.of(timed("Endurance", "2027-02-01T20:00:00Z", "2027-02-02T02:00:00Z"),
                timed("Until midnight", "2027-02-03T20:00:00Z", "2027-02-04T00:00:00Z")), NOW);
        var untilMidnight = NextEventView.of(List.of(timed("Until midnight", "2027-02-03T20:00:00Z", "2027-02-04T00:00:00Z")), NOW);

        // then
        assertThat(view.shown().time()).isEqualTo("Mon 1 February 2027, 20:00 – Tue 2 February 2027, 02:00 UTC");
        assertThat(untilMidnight.shown().time()).as("midnight belongs to the first day").isEqualTo("Wednesday, 3 February 2027, 20:00 UTC");
    }

    @ParameterizedTest
    @ValueSource(strings = {"x", "\uD83C\uDFC1", "e\u0301", "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"})
    void givenAHugeTitle_whenBuilding_thenItIsCutBetweenCharacters(String character) {
        // given
        var event = timed("A" + character.repeat(5000), "2027-02-01T20:30:00Z", "2027-02-01T22:00:00Z");

        // when
        var view = NextEventView.of(List.of(event), NOW);

        // then
        var title = view.shown().title();
        assertThat(title).hasSizeBetween(190, 200).endsWith("…");
        assertThat(title.substring(1, title.length() - 1).replace(character, "")).as("parts of a character").isEmpty();
        assertThat(view.events().getFirst().title()).isEqualTo(title);
    }

    @Test
    void givenATitleOfExactlyTheLimit_whenBuilding_thenItStays() {
        // given
        var title = "x".repeat(200);

        // when
        var view = NextEventView.of(List.of(timed(title, "2027-02-01T20:30:00Z", "2027-02-01T22:00:00Z")), NOW);

        // then
        assertThat(view.shown().title()).isEqualTo(title);
    }

    @Test
    void givenNoOccurrence_whenBuilding_thenThereIsNoView() {
        // when / then
        assertThat(NextEventView.of(List.of(), NOW)).isNull();
    }

    private static CalendarOccurrence timed(String title, String start, String end) {
        return new CalendarOccurrence("uid", Instant.parse(start), Instant.parse(end), null, null, false, title, null, null);
    }

    private static CalendarOccurrence allDay(String title, String start, String end) {
        return new CalendarOccurrence("uid", null, null, LocalDate.parse(start), LocalDate.parse(end), true, title, null, null);
    }
}
