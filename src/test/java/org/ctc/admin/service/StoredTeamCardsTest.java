package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.ctc.discord.picks.PickGatewayMessage;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.StatsSeasonService;
import org.ctc.domain.stats.StatsChoice;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StoredTeamCardsTest {
	private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1};

	@TempDir
	Path uploads;
	private final StatsSeasonService seasons = mock(StatsSeasonService.class);
	private final Season older = season(2025, 4);
	private final Season newer = season(2026, 5);
	private final Team alpha = team("Test Alpha", "T-ALF");
	private TeamCardService files;
	private StoredTeamCards cards;

	@BeforeEach
	void setUp() {
		// given
		files = new TeamCardService(null, null, null, null, null, null, null, null, null, null, uploads.toString());
		cards = new StoredTeamCards(seasons, files);
		when(seasons.counted()).thenReturn(List.of(older, newer));
	}

	@Test
	void givenCardsInTwoSeasons_whenReadingTheNewest_thenItIsTheLaterSeason() throws IOException {
		// given
		store(enter(older, alpha), PNG);
		var latest = enter(newer, alpha);
		var file = store(latest, PNG);
		Files.setLastModifiedTime(file, FileTime.from(LocalDate.of(2026, 12, 28).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant()));
		// when
		var card = cards.newest(alpha.getId()).orElseThrow();
		// then
		assertThat(card.seasonTeamId()).isEqualTo(latest.getId());
		assertThat(card.seasonId()).isEqualTo(newer.getId());
		assertThat(card.seasonTitle()).isEqualTo(newer.title());
		assertThat(card.teamName()).isEqualTo("Test Alpha");
		assertThat(card.generatedOn()).isEqualTo(LocalDate.of(2026, 12, 28));
		assertThat(card.image().bytes()).isEqualTo(PNG);
	}

	@Test
	void givenNewestSeasonWithoutCard_whenReading_thenTheOlderCardNamesItsOwnSeason() throws IOException {
		// given
		store(enter(older, alpha), PNG);
		enter(newer, alpha);
		// when / then
		assertThat(cards.newest(alpha.getId())).get().extracting(StoredTeamCards.StoredCard::seasonTitle).isEqualTo(older.title());
		assertThat(cards.inSeason(alpha.getId(), newer.getId())).as("a chosen season never shows another one").isEmpty();
		assertThat(cards.inSeason(alpha.getId(), older.getId())).isPresent();
	}

	@Test
	void givenParentWhoseSubTeamSharesItsShortName_whenReading_thenOnlyTheSubTeamHasTheCard() throws IOException {
		// given
		var sub = team("Test Alpha One", "T-ALF");
		sub.setParentTeam(alpha);
		alpha.getSubTeams().add(sub);
		enter(newer, alpha);
		store(enter(newer, sub), PNG);
		// when / then
		assertThat(cards.newest(alpha.getId())).isEmpty();
		assertThat(cards.newest(sub.getId())).get().extracting(StoredTeamCards.StoredCard::teamId).isEqualTo(sub.getId());
	}

	@Test
	void givenReplacedTeam_whenReading_thenOnlySeasonsItFinishedCount() throws IOException {
		// given
		var successor = team("Test Bravo", "T-ALF");
		store(enter(older, alpha), PNG);
		var replaced = enter(newer, alpha);
		replaced.setSuccessor(enter(newer, successor));
		store(replaced, PNG);
		// when / then
		assertThat(cards.inSeason(alpha.getId(), newer.getId())).as("the file may be that of the successor").isEmpty();
		assertThat(cards.newest(alpha.getId())).get().extracting(StoredTeamCards.StoredCard::seasonId).isEqualTo(older.getId());
		assertThat(cards.bySeasonTeam(replaced.getId())).isEmpty();
		assertThat(cards.newest(successor.getId())).isPresent();
		when(seasons.counted()).thenReturn(List.of(newer));
		assertThat(cards.choices("alpha")).as("a team without a card of its own is not offered").isEmpty();
	}

	@Test
	void givenUnusableFile_whenReading_thenEmpty() throws IOException {
		// given
		var file = store(enter(newer, alpha), new byte[0]);
		assertThat(cards.newest(alpha.getId())).as("empty file").isEmpty();
		Files.writeString(file, "not a png at all");
		assertThat(cards.newest(alpha.getId())).as("foreign content").isEmpty();
		Files.write(file, PNG);
		try (var large = new RandomAccessFile(file.toFile(), "rw")) {
			large.setLength(PickGatewayMessage.Image.MAX_BYTES + 1L);
		}
		// when / then
		assertThat(cards.newest(alpha.getId())).as("above the limit").isEmpty();
	}

	@Test
	void givenSeasonTeam_whenReadingItsCard_thenOnlyCountedSeasonsAnswer() throws IOException {
		// given
		var entry = enter(newer, alpha);
		store(entry, PNG);
		// when / then
		assertThat(cards.bySeasonTeam(entry.getId())).isPresent();
		assertThat(cards.bySeasonTeam(UUID.randomUUID())).isEmpty();
		when(seasons.counted()).thenReturn(List.of(older));
		assertThat(cards.bySeasonTeam(entry.getId())).as("the season no longer counts").isEmpty();
	}

	@Test
	void givenBackgroundsInTwoSeasons_whenReadingTheNewest_thenItIsTheLaterSeason() throws IOException {
		// given
		background(enter(older, alpha), 1);
		background(enter(newer, alpha), 2);
		// when / then
		assertThat(cards.newestStatsBackground(alpha.getId())).get().isEqualTo(png(2));
		assertThat(cards.statsBackground(alpha.getId(), older.getId())).get().isEqualTo(png(1));
	}

	@Test
	void givenNewestSeasonWithoutBackground_whenReading_thenTheOlderOneCountsOnlyAlltime() throws IOException {
		// given
		background(enter(older, alpha), 1);
		enter(newer, alpha);
		// when / then
		assertThat(cards.newestStatsBackground(alpha.getId())).isPresent();
		assertThat(cards.statsBackground(alpha.getId(), newer.getId())).isEmpty();
	}

	@Test
	void givenParentThatNeverRacedItself_whenReadingTheNewest_thenItsSubTeamLendsTheBackground() throws IOException {
		// given
		background(enter(older, sub("Test Alpha C")), 1);
		background(enter(newer, sub("Test Alpha B")), 2);
		background(enter(newer, sub("Test Alpha A")), 3);
		// when / then
		assertThat(cards.newestStatsBackground(alpha.getId())).as("the latest season, the first name").get().isEqualTo(png(3));
	}

	@Test
	void givenParentWithAnOlderBackgroundOfItsOwn_whenReadingTheNewest_thenItWinsOverANewerSubTeam() throws IOException {
		// given
		background(enter(older, alpha), 1);
		background(enter(newer, sub("Test Alpha A")), 2);
		// when / then
		assertThat(cards.newestStatsBackground(alpha.getId())).get().isEqualTo(png(1));
	}

	@Test
	void givenReplacedTeam_whenReadingItsBackground_thenEmpty() throws IOException {
		// given
		var replaced = enter(newer, alpha);
		replaced.setSuccessor(enter(newer, team("Test Bravo", "T-ALF")));
		background(replaced, 1);
		// when / then
		assertThat(cards.newestStatsBackground(alpha.getId())).as("the file is that of the successor").isEmpty();
	}

	@Test
	void givenUnusableBackgroundOrOnlyATeamCard_whenReading_thenEmpty() throws IOException {
		// given
		var entry = enter(newer, alpha);
		store(entry, PNG);
		assertThat(cards.newestStatsBackground(alpha.getId())).as("the team card does not step in").isEmpty();
		var file = background(entry, 1);
		Files.write(file, new byte[0]);
		assertThat(cards.newestStatsBackground(alpha.getId())).as("empty file").isEmpty();
		Files.writeString(file, "not a png at all");
		assertThat(cards.newestStatsBackground(alpha.getId())).as("foreign content").isEmpty();
		Files.write(file, PNG);
		try (var large = new RandomAccessFile(file.toFile(), "rw")) {
			large.setLength(PickGatewayMessage.Image.MAX_BYTES + 1L);
		}
		// when / then
		assertThat(cards.newestStatsBackground(alpha.getId())).as("above the limit").isEmpty();
	}

	private Team sub(String name) {
		var sub = team(name, name);
		sub.setParentTeam(alpha);
		alpha.getSubTeams().add(sub);
		return sub;
	}

	private Path background(SeasonTeam entry, int mark) throws IOException {
		var file = files.statsBackgroundFile(entry);
		Files.createDirectories(file.getParent());
		return Files.write(file, png(mark));
	}

	private static byte[] png(int mark) {
		byte[] png = PNG.clone();
		png[png.length - 1] = (byte) mark;
		return png;
	}

	@Test
	void givenTeamsWithAndWithoutCard_whenListingChoices_thenOfferEachTeamWithACardOnce() throws IOException {
		// given
		var bravo = team("Test Bravo", "T-BRV");
		store(enter(older, alpha), PNG);
		store(enter(newer, alpha), PNG);
		enter(newer, bravo);
		// when / then
		assertThat(cards.choices("t-")).containsExactly(new StatsChoice("Test Alpha (T-ALF)", alpha.getId().toString()));
		assertThat(cards.choices("bravo")).isEmpty();
	}

	private Path store(SeasonTeam entry, byte[] content) throws IOException {
		var file = uploads.resolve(files.getCardPath(entry).substring("/uploads/".length()));
		Files.createDirectories(file.getParent());
		return Files.write(file, content);
	}

	private static SeasonTeam enter(Season season, Team team) {
		var entry = new SeasonTeam(season, team);
		entry.setId(UUID.randomUUID());
		season.getSeasonTeams().add(entry);
		return entry;
	}

	private static Season season(int year, int number) {
		var season = new Season("Season " + number, year, number);
		season.setId(UUID.randomUUID());
		season.setSeasonTeams(new ArrayList<>());
		return season;
	}

	private static Team team(String name, String shortName) {
		var team = new Team(name, shortName);
		team.setId(UUID.randomUUID());
		team.setSubTeams(new ArrayList<>());
		return team;
	}
}
