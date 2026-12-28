package org.ctc.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class BroadcastTest {

	@ParameterizedTest
	@CsvSource({"https://youtu.be/a?t=1&b=2, https://youtu.be/a?t=1&b=2", "' HTTP://example.test/live ', HTTP://example.test/live",
			"https://example.test/größe, https://example.test/gr%C3%B6%C3%9Fe"})
	void givenAWebAddress_whenReadingTheBroadcastOfAMatchup_thenItIsALink(String stored, String url) {
		// given
		var matchup = new PlayoffMatchup();
		matchup.setStreamLink(stored);

		// when / then
		assertThat(Broadcast.of(matchup).url()).isEqualTo(url);
		assertThat(Broadcast.of(matchup).getLabel()).isEqualTo("Watch the broadcast");
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"", " ", "see Discord", "youtu.be/a", "//example.test/a", "javascript:alert(1)", "data:text/html,a", "ftp://example.test/a",
			"https://user@example.test/a", "https://user:secret@example.test/a", "https:///a", "https:example.test", "https://example.test/a b", "https://example.test\\@other.test"})
	void givenAnyOtherText_whenReadingTheBroadcastOfAMatch_thenThereIsNone(String stored) {
		// given
		var match = new Match();
		match.setStreamLink(stored);
		match.setStreamer("Test streamer");

		// when / then
		assertThat(Broadcast.of(match)).isNull();
	}

	@Test
	void givenAStreamer_whenNamingTheBroadcast_thenTheLabelNamesHim() {
		// given
		var match = new Match();
		match.setStreamLink("https://example.test/a");
		match.setStreamer(" Test streamer ");

		// when / then
		assertThat(Broadcast.of(match).getLabel()).isEqualTo("Watch the broadcast by Test streamer");
	}

	@Test
	void givenABye_whenReadingTheBroadcast_thenThereIsNone() {
		// given
		var matchup = new PlayoffMatchup();
		matchup.setStreamLink("https://example.test/a");
		matchup.setBye(true);

		// when / then
		assertThat(Broadcast.of(matchup)).isNull();
	}

	@Test
	void givenAKnockoutRace_whenReadingTheBroadcast_thenItsMatchupDecides() {
		// given
		var race = new Race();
		var match = new Match();
		match.setStreamLink("https://example.test/match");
		race.setMatch(match);
		assertThat(Broadcast.of(race).url()).isEqualTo("https://example.test/match");

		// when
		race.setPlayoffMatchup(new PlayoffMatchup());

		// then
		assertThat(Broadcast.of(race)).isNull();
	}

	@Test
	void givenAnUnusableStoredText_whenSaving_thenOnlyTheSameTextIsAccepted() {
		// when / then
		assertThat(Broadcast.accepts("see Discord ", "see Discord")).isTrue();
		assertThat(Broadcast.accepts("see Discord!", "see Discord")).isFalse();
		assertThat(Broadcast.accepts("see Discord", null)).isFalse();
		assertThat(Broadcast.accepts(null, "see Discord")).isTrue();
	}
}
