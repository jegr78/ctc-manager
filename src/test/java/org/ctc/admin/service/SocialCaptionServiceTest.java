package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;
import org.ctc.admin.service.SocialCaptionService.Outcome;
import org.ctc.admin.service.SocialCaptionService.Pairing;
import org.ctc.admin.service.SocialCaptionService.Ranked;
import org.ctc.admin.service.SocialCaptionService.Result;
import org.ctc.admin.service.SocialCaptionService.Standing;
import org.junit.jupiter.api.Test;

class SocialCaptionServiceTest {

	private static final String LINK = "https://example.org/ctc/season/2027-1-spring-cup/matchday/matchday-4.html";

	private final SocialCaptionService captions = new SocialCaptionService();

	private final List<Pairing> pairings = List.of(
			new Pairing("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", "Fri, 19 Dec. 20:00 GMT"),
			new Pairing("Test Charlie", "T-CHA", "Test Delta", "T-DEL", null));

	@Test
	void givenPairingsAndLink_whenAnnounced_thenShortTextNamesEveryPairingWithLinkAndHashtags() {
		// when
		var texts = captions.announcement("Spring Cup (2027)", "Matchday 4", pairings, LINK);

		// then
		assertThat(texts.shortText()).isEqualTo("""
				Matchday 4 pairings are set: T-ALF vs T-BRV, T-CHA vs T-DEL
				%s
				#CTC #GT7 #SimRacing""".formatted(LINK));
	}

	@Test
	void givenPairingsAndLink_whenAnnounced_thenLongTextListsFullNamesWithTheirStart() {
		// when
		var texts = captions.announcement("Spring Cup (2027)", "Matchday 4", pairings, LINK);

		// then
		assertThat(texts.longText()).isEqualTo("""
				Spring Cup (2027) · Matchday 4 pairings

				Test Alpha vs Test Bravo · Fri, 19 Dec. 20:00 GMT
				Test Charlie vs Test Delta

				Full schedule: %s

				#CTC #GT7 #GranTurismo7 #SimRacing #Esports""".formatted(LINK));
	}

	@Test
	void givenLink_whenAnnounced_thenInstagramPointsToTheBioInsteadOfTheUrl() {
		// when
		var texts = captions.announcement("Spring Cup (2027)", "Matchday 4", pairings, LINK);

		// then
		assertThat(texts.instagramText()).as("Instagram captions do not link")
				.doesNotContain("https://")
				.contains("Full schedule: link in bio")
				.startsWith("Spring Cup (2027) · Matchday 4 pairings\n\nTest Alpha vs Test Bravo");
	}

	@Test
	void givenNoLink_whenAnnounced_thenNoTextHasALinkLine() {
		// when
		var texts = captions.announcement("Spring Cup (2027)", "Matchday 4", pairings, null);

		// then
		assertThat(texts.shortText()).isEqualTo("Matchday 4 pairings are set: T-ALF vs T-BRV, T-CHA vs T-DEL\n#CTC #GT7 #SimRacing");
		assertThat(List.of(texts.longText(), texts.instagramText()))
				.allSatisfy(text -> assertThat(text).doesNotContain("Full schedule").doesNotContain("null"));
	}

	@Test
	void givenManyPairings_whenAnnounced_thenShortTextStaysWithinTheLimitAndCountsTheRest() {
		// given
		var many = IntStream.rangeClosed(1, 24)
				.mapToObj(i -> new Pairing("Home " + i, "T-HOME" + i, "Away " + i, "T-AWAY" + i, null))
				.toList();

		// when
		var text = captions.announcement("Spring Cup (2027)", "Matchday 4", many, LINK).shortText();

		// then
		assertThat(text.length()).as("X and Bluesky limit, link counted in full").isLessThanOrEqualTo(SocialCaptionService.SHORT_LIMIT);
		assertThat(text).contains("T-HOME1 vs T-AWAY1").containsPattern("and \\d+ more\n").endsWith("#CTC #GT7 #SimRacing");
	}

	@Test
	void givenOverlongLabelAndLink_whenAnnounced_thenShortTextIsCutButKeepsTheLink() {
		// given
		String label = "Matchday " + "x".repeat(300);
		String longLink = "https://example.test/" + "y".repeat(200);

		// when
		var withTags = captions.announcement("Spring Cup", label, List.of(), LINK).shortText();
		var linkOnly = captions.announcement("Spring Cup", label, List.of(), longLink).shortText();

		// then
		assertThat(withTags.length()).as("X and Bluesky limit").isLessThanOrEqualTo(SocialCaptionService.SHORT_LIMIT);
		assertThat(withTags).contains("…\n" + LINK).endsWith("#CTC #GT7 #SimRacing");
		assertThat(linkOnly.length()).as("X and Bluesky limit").isLessThanOrEqualTo(SocialCaptionService.SHORT_LIMIT);
		assertThat(linkOnly).as("hashtags give way to a long link").endsWith(longLink);
	}

	@Test
	void givenResults_whenSummarisingTheMatchday_thenEveryScoreIsListedWithItsNote() {
		// given
		var results = List.of(
				new Result("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", 52, 38, Outcome.HOME, false, false),
				new Result("Test Charlie", "T-CHA", "Test Delta", "T-DEL", 45, 45, Outcome.AWAY, false, true),
				new Result("Test Echo", "T-ECH", "Test Fox", "T-FOX", 0, 60, Outcome.AWAY, true, false));

		// when
		var texts = captions.matchdayResults("Spring Cup (2027)", "Matchday 4", results, LINK);

		// then
		assertThat(texts.shortText()).isEqualTo("""
				Matchday 4 results: T-ALF 52:38 T-BRV, T-CHA 45:45 T-DEL (TB: T-DEL), T-ECH 0:60 T-FOX (w/o)
				%s
				#CTC #GT7 #SimRacing""".formatted(LINK));
		assertThat(texts.longText()).isEqualTo("""
				Spring Cup (2027) · Matchday 4 results

				Test Alpha 52 : 38 Test Bravo
				Test Charlie 45 : 45 Test Delta (tie-break: Test Delta)
				Test Echo 0 : 60 Test Fox (walkover)

				All results: %s

				#CTC #GT7 #GranTurismo7 #SimRacing #Esports""".formatted(LINK));
		assertThat(texts.instagramText()).contains("All results: link in bio").doesNotContain("https://");
	}

	@Test
	void givenEachOutcome_whenAnnouncingOneMatch_thenTheHeadlineNamesTheWinnerFirst() {
		// when / then
		assertThat(headline(new Result("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", 52, 38, Outcome.HOME, false, false)))
				.isEqualTo("T-ALF beat T-BRV 52:38 in Matchday 4");
		assertThat(headline(new Result("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", 38, 52, Outcome.AWAY, false, false)))
				.as("the winner's score comes first").isEqualTo("T-BRV beat T-ALF 52:38 in Matchday 4");
		assertThat(headline(new Result("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", 45, 45, Outcome.DRAW, false, false)))
				.isEqualTo("T-ALF and T-BRV draw 45:45 in Matchday 4");
		assertThat(headline(new Result("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", 45, 45, Outcome.AWAY, false, true)))
				.isEqualTo("T-BRV beat T-ALF 45:45 on tie-break in Matchday 4");
		assertThat(headline(new Result("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", 60, 0, Outcome.HOME, true, false)))
				.isEqualTo("T-ALF win against T-BRV by walkover in Matchday 4");
	}

	@Test
	void givenOneMatch_whenAnnounced_thenLongTextsShowTheFullScoreLine() {
		// when
		var texts = captions.matchResult("Spring Cup (2027)", "Matchday 4",
				new Result("Test Alpha", "T-ALF", "Test Bravo", "T-BRV", 52, 38, Outcome.HOME, false, false), null);

		// then
		assertThat(texts.longText()).isEqualTo("""
				Spring Cup (2027) · Matchday 4

				Test Alpha 52 : 38 Test Bravo

				#CTC #GT7 #GranTurismo7 #SimRacing #Esports""");
		assertThat(texts.shortText()).isEqualTo("T-ALF beat T-BRV 52:38 in Matchday 4\n#CTC #GT7 #SimRacing");
	}

	private String headline(Result result) {
		return captions.matchResult("Spring Cup (2027)", "Matchday 4", result, null).shortText().split("\n")[0];
	}

	@Test
	void givenTable_whenSharingStandings_thenShortTextRanksShortNamesAndLongTextShowsRecords() {
		// given
		var table = List.of(new Standing("Test Alpha", "T-ALF", 15, 5, 0, 0), new Standing("Test Bravo", "T-BRV", 9, 3, 0, 2));

		// when
		var texts = captions.standings("Spring Cup (2027)", table, LINK);

		// then
		assertThat(texts.shortText()).isEqualTo("""
				Spring Cup (2027) standings: 1. T-ALF 15, 2. T-BRV 9
				%s
				#CTC #GT7 #SimRacing""".formatted(LINK));
		assertThat(texts.longText()).isEqualTo("""
				Spring Cup (2027) · Standings

				1. Test Alpha · 15 pts (5-0-0)
				2. Test Bravo · 9 pts (3-0-2)

				Full table: %s

				#CTC #GT7 #GranTurismo7 #SimRacing #Esports""".formatted(LINK));
		assertThat(texts.instagramText()).contains("Full table: link in bio");
	}

	@Test
	void givenTwentyTeams_whenSharingStandings_thenTheShortTextStaysWithinTheLimit() {
		// given
		var table = IntStream.rangeClosed(1, 20).mapToObj(i -> new Standing("Test Team " + i, "T-TEAM" + i, 40 - i, 9, 1, 2)).toList();

		// when
		var text = captions.standings("Spring Cup (2027)", table, LINK).shortText();

		// then
		assertThat(text.length()).isLessThanOrEqualTo(SocialCaptionService.SHORT_LIMIT);
		assertThat(text).startsWith("Spring Cup (2027) standings: 1. T-TEAM1 39, ").containsPattern("and \\d+ more\n");
	}

	@Test
	void givenRankingWithSubtitle_whenSharing_thenTitleAndSubtitleLeadAndNoLinkIsAdded() {
		// when
		var texts = captions.powerRankings("Power Rankings 2027", "After Matchday 2 ",
				List.of(new Ranked(1, "Test Alpha", "T-ALF"), new Ranked(3, "Test Bravo", "T-BRV")));

		// then
		assertThat(texts.shortText()).isEqualTo("Power Rankings 2027 · After Matchday 2: 1. T-ALF, 3. T-BRV\n#CTC #GT7 #SimRacing");
		assertThat(texts.longText()).isEqualTo("""
				Power Rankings 2027 · After Matchday 2

				1. Test Alpha
				3. Test Bravo

				#CTC #GT7 #GranTurismo7 #SimRacing #Esports""");
		assertThat(texts.instagramText()).isEqualTo(texts.longText());
	}
}
