package org.ctc.admin.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.ctc.admin.service.DriverListService.DriverRow;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.dataimport.DriverNameComparison;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.PsnAliasRepository;
import org.ctc.domain.repository.TeamRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DriverDuplicateServiceTest {

	private final DriverListService driverList = mock(DriverListService.class);
	private final TeamRepository teams = mock(TeamRepository.class);
	private final DriverDuplicateService service = new DriverDuplicateService(driverList, teams,
			new DriverNameComparison(new DriverMatchingService(mock(DriverRepository.class), mock(PsnAliasRepository.class))));

	private final Season older = season(2024);
	private final Season newer = season(2025);
	private final Team red = new Team("Test Red", "RED");
	private final Team blue = new Team("Test Blue", "BLU 1");

	@BeforeEach
	void provideTeamTags() {
		when(teams.findAll()).thenReturn(List.of(red, blue));
	}

	@ParameterizedTest
	@CsvSource({
			"RED_Falcon001, BLU_Falcon001",
			"Walrus, Walrus-46",
			"RED_Otter, RED-Otter62",
			"RED_B4dger__, B4dger__",
			"Heron-k88, RED_Heronk88",
			"RED_Maria, RED_Marya",
			"RED_Falcon01, BLU_Falcon1",
			"BigBadgerHudson, RED_Hudson",
	})
	void givenNamesOfOnePerson_whenSearched_thenThePairIsACandidate(String first, String second) {
		// given
		drivers(row(first), row(second));

		// when / then
		assertThat(service.findCandidates()).as(first + " and " + second).hasSize(1);
	}

	@ParameterizedTest
	@CsvSource({
			"RED_Otter, RED_Heron",
			"RED_Neo, RED_Reno",
			"RED_T4, RED_T9",
			"RED_Driver01, RED_Driver02",
			"BLU_Ann, BLU_Annika",
	})
	void givenDifferentNames_whenSearched_thenThereIsNoCandidate(String first, String second) {
		// given
		drivers(row(first), row(second));

		// when / then
		assertThat(service.findCandidates()).as(first + " and " + second).isEmpty();
	}

	@Test
	void givenAliasOfOneDriver_whenItMatchesAnotherProfile_thenThePairIsACandidate() {
		// given
		drivers(new DriverRow(driver("Completely_New"), List.of("RED_Falcon"), List.of(), List.of()), row("BLU_Falcon7"));

		// when / then
		assertThat(service.findCandidates()).hasSize(1);
	}

	@Test
	void givenDriversOfDifferentSeasons_whenSearched_thenTheMostRecentProfileIsProposedToKeep() {
		// given
		drivers(row("RED_Falcon", older), row("BLU_Falcon", newer));

		// when
		var candidate = service.findCandidates().getFirst();

		// then
		assertThat(candidate.keep().driver().getPsnId()).isEqualTo("BLU_Falcon");
		assertThat(candidate.other().driver().getPsnId()).isEqualTo("RED_Falcon");
		assertThat(candidate.sharedSeasons()).isEmpty();
	}

	@Test
	void givenPairRegisteredInTheSameSeason_whenSearched_thenItNamesTheSeasonAndComesLast() {
		// given
		drivers(row("RED_Falcon", older), row("BLU_Falcon", older), row("RED_Maria", older), row("RED_Marya", newer));

		// when
		var candidates = service.findCandidates();

		// then
		assertThat(candidates).extracting(candidate -> candidate.keep().driver().getPsnId())
				.containsExactly("RED_Marya", "RED_Falcon");
		assertThat(candidates.getLast().sharedSeasons()).containsExactly(older.getDisplayLabel());
	}

	@Test
	void givenSharedNickname_whenSearched_thenTheReasonNamesTheMatchingNames() {
		// given
		var first = driver("RED_Driver01");
		first.setNickname("Christopher");
		var second = driver("BLU_Driver02");
		second.setNickname("BLU Christopher");
		drivers(new DriverRow(first, List.of(), List.of(), List.of()), new DriverRow(second, List.of(), List.of(), List.of()));

		// when
		var candidates = service.findCandidates();

		// then
		assertThat(candidates).singleElement().satisfies(candidate -> assertThat(candidate.reason())
				.isEqualTo("Christopher and BLU Christopher: same name apart from team tag, separators and number"));
	}

	private void drivers(DriverRow... rows) {
		when(driverList.rows()).thenReturn(new ArrayList<>(Arrays.asList(rows)));
	}

	private DriverRow row(String psnId, Season... seasons) {
		var driver = driver(psnId);
		return new DriverRow(driver, List.of(), Arrays.stream(seasons).map(season -> new SeasonDriver(season, driver, red)).toList(), List.of(red));
	}

	private static Driver driver(String psnId) {
		var driver = new Driver(psnId, psnId);
		driver.setId(UUID.randomUUID());
		return driver;
	}

	private static Season season(int year) {
		var season = new Season("Test Season " + year, year, 1);
		season.setId(UUID.randomUUID());
		return season;
	}
}
