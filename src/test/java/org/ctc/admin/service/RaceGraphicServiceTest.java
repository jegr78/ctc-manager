package org.ctc.admin.service;

import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.RaceAttachmentRepository;
import org.ctc.domain.repository.RaceRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RaceGraphicServiceTest {
    @Mock private org.ctc.domain.service.ScoreWriteLockService scoreLocks;

	@Mock
	private RaceRepository raceRepository;
	@Mock
	private RaceAttachmentRepository raceAttachmentRepository;
	@Mock
	private LineupGraphicService lineupGraphicService;
	@Mock
	private ResultsGraphicService resultsGraphicService;
	@Mock
	private ProvisionalScoresGraphicService provisionalScoresGraphicService;
	@Mock
	private SettingsGraphicService settingsGraphicService;
	@Mock
	private LobbySettingsGraphicService lobbySettingsGraphicService;
	@Mock
	private OverlayGraphicService overlayGraphicService;

	@Mock
	private TeamCardService teamCardService;
	@Mock
	private org.springframework.transaction.PlatformTransactionManager transactions;

	@InjectMocks
	private RaceGraphicService service;


    @Test void givenIdentityLockFailure_whenGeneratingGraphic_thenDoNotRenderOrRecordStalePairing() {
        var raceId=UUID.randomUUID();
        org.mockito.Mockito.doThrow(new org.ctc.domain.exception.BusinessRuleException("Test identity changed")).when(scoreLocks).lockRace(raceId);
        assertThatThrownBy(() -> service.generateResults(raceId)).isInstanceOf(org.ctc.domain.exception.BusinessRuleException.class).hasMessageContaining("identity changed");
        org.mockito.Mockito.verifyNoInteractions(raceRepository,resultsGraphicService,raceAttachmentRepository);
    }

    @Test
    void givenExistingResultGraphic_whenRegenerating_thenKeepAttachmentIdentityAndAvoidDuplicateLinks() throws Exception {
        // given
        var home = new Team("Test home", "T-HOM"); var away = new Team("Test away", "T-AWY");
        var day = org.ctc.domain.service.PhaseTestFixtures.matchdayInRegularPhase(new Season("Test season"), "Test round", 1);
        var race = new Race(); race.setId(UUID.randomUUID()); race.setMatchday(day); race.setMatch(new Match(day, home, away));
        String url = "/uploads/races/" + race.getId() + "/results.png";
        var original = new RaceAttachment(race, AttachmentType.FILE, "Previous results", url); original.setId(UUID.randomUUID());
        race.getAttachments().add(original);
        when(raceRepository.findById(race.getId())).thenReturn(java.util.Optional.of(race));
        when(resultsGraphicService.generateResults(race)).thenReturn(url);
        // when
        service.generateResults(race.getId());
        // then
        var order = org.mockito.Mockito.inOrder(teamCardService, transactions, scoreLocks);
        order.verify(teamCardService).renderAhead(java.util.List.of(race.getId()), true);
        order.verify(transactions).getTransaction(argThat(definition -> definition.getIsolationLevel()
                == org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED));
        order.verify(scoreLocks).lockRace(race.getId());
        verify(raceAttachmentRepository).save(original);
        assertThat(race.getAttachments()).containsExactly(original);
    }

	@Test
	void givenRace_whenGenerateResults_thenCreatesAttachment() throws Exception {
		// given
		var homeTeam = createTeam("HOM", "Home");
		var awayTeam = createTeam("AWY", "Away");
		var matchday = new Matchday();
		matchday.setId(UUID.randomUUID());
		matchday.setLabel("MD 1");
		matchday.setPhase(new SeasonPhase(new Season("S"), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0));
		var match = new Match(matchday, homeTeam, awayTeam);
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setMatch(match);

		when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
		when(resultsGraphicService.generateResults(race)).thenReturn("/uploads/races/" + race.getId() + "/results.png");

		// when
		service.generateResults(race.getId());

		// then
		verify(raceAttachmentRepository).save(argThat(att ->
				"MD 1-HOM-AWY-Results".equals(att.getName())
						&& att.getUrl().endsWith("/results.png")
						&& att.getType() == AttachmentType.FILE));
	}

	@Test
	void givenRace_whenGenerateProvisional_thenCreatesAttachment() throws Exception {
		// given
		var homeTeam = createTeam("HOM", "Home");
		var awayTeam = createTeam("AWY", "Away");
		var matchday = new Matchday();
		matchday.setId(UUID.randomUUID());
		matchday.setLabel("MD 1");
		matchday.setPhase(new SeasonPhase(new Season("S"), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0));
		var match = new Match(matchday, homeTeam, awayTeam);
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setMatch(match);

		when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
		when(provisionalScoresGraphicService.generateProvisionalFile(race))
				.thenReturn("/uploads/races/" + race.getId() + "/provisional.png");

		// when
		service.generateProvisional(race.getId());

		// then
		verify(raceAttachmentRepository).save(argThat(att ->
				"MD 1-HOM-AWY-Provisional".equals(att.getName())
						&& att.getUrl().endsWith("/provisional.png")
						&& att.getType() == AttachmentType.FILE));
	}

	@Test
	void givenGraphicServiceFailure_whenGenerateResults_thenRethrowsException() throws Exception {
		// given
		var race = new Race();
		race.setId(UUID.randomUUID());

		when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
		when(resultsGraphicService.generateResults(race)).thenThrow(new RuntimeException("Playwright failed"));

		// when / then
		assertThatThrownBy(() -> service.generateResults(race.getId()))
				.isInstanceOf(RuntimeException.class)
				.hasMessageContaining("Playwright failed");
	}


	@Test
	void givenRace_whenGenerateSettings_thenCreatesAttachment() throws Exception {
		// given
		var homeTeam = createTeam("HOM", "Home");
		var awayTeam = createTeam("AWY", "Away");
		var matchday = new Matchday();
		matchday.setId(UUID.randomUUID());
		matchday.setLabel("MD 1");
		matchday.setPhase(new SeasonPhase(new Season("S"), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0));
		var match = new Match(matchday, homeTeam, awayTeam);
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setMatch(match);

		when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
		when(settingsGraphicService.generateSettings(race)).thenReturn("/uploads/races/" + race.getId() + "/settings.png");

		// when
		service.generateSettings(race.getId());

		// then
		verify(raceAttachmentRepository).save(argThat(att ->
				"MD 1-HOM-AWY-Settings".equals(att.getName())
						&& att.getUrl().endsWith("/settings.png")
						&& att.getType() == AttachmentType.FILE));
	}

	@Test
	void givenGraphicServiceFailure_whenGenerateSettings_thenRethrowsException() throws Exception {
		// given
		var race = new Race();
		race.setId(UUID.randomUUID());

		when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
		when(settingsGraphicService.generateSettings(race)).thenThrow(new RuntimeException("Playwright failed"));

		// when / then
		assertThatThrownBy(() -> service.generateSettings(race.getId()))
				.isInstanceOf(RuntimeException.class)
				.hasMessageContaining("Playwright failed");
	}


	@Test
	void givenRace_whenGenerateLobbySettings_thenCreatesAttachment() throws Exception {
		// given
		var homeTeam = createTeam("HOM", "Home");
		var awayTeam = createTeam("AWY", "Away");
		var matchday = new Matchday();
		matchday.setId(UUID.randomUUID());
		matchday.setLabel("MD 1");
		matchday.setPhase(new SeasonPhase(new Season("S"), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0));
		var match = new Match(matchday, homeTeam, awayTeam);
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setMatch(match);

		when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
		when(lobbySettingsGraphicService.generateLobbySettings(race))
				.thenReturn("/uploads/races/" + race.getId() + "/lobby-settings.png");

		// when
		service.generateLobbySettings(race.getId());

		// then
		verify(raceAttachmentRepository).save(argThat(att ->
				"MD 1-HOM-AWY-LobbySettings".equals(att.getName())
						&& att.getUrl().endsWith("/lobby-settings.png")
						&& att.getType() == AttachmentType.FILE));
	}

	@Test
	void givenGraphicServiceFailure_whenGenerateLobbySettings_thenRethrowsException() throws Exception {
		// given
		var race = new Race();
		race.setId(UUID.randomUUID());

		when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
		when(lobbySettingsGraphicService.generateLobbySettings(race))
				.thenThrow(new RuntimeException("Playwright failed"));

		// when / then
		assertThatThrownBy(() -> service.generateLobbySettings(race.getId()))
				.isInstanceOf(RuntimeException.class)
				.hasMessageContaining("Playwright failed");
	}


	@Test
	void givenRace_whenGenerateLineup_thenCreatesAttachment() throws Exception {
		// given
		var homeTeam = createTeam("HOM", "Home");
		var awayTeam = createTeam("AWY", "Away");
		var matchday = new Matchday();
		matchday.setId(UUID.randomUUID());
		matchday.setLabel("MD 1");
		matchday.setPhase(new SeasonPhase(new Season("S"), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0));
		var match = new Match(matchday, homeTeam, awayTeam);
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(matchday);
		race.setMatch(match);

		when(raceRepository.findById(race.getId())).thenReturn(Optional.of(race));
		when(lineupGraphicService.generateLineup(race)).thenReturn("/uploads/races/" + race.getId() + "/lineup.png");

		// when
		service.generateLineup(race.getId());

		// then
		verify(raceAttachmentRepository).save(argThat(att ->
				"MD 1-HOM-AWY-Lineups".equals(att.getName())
						&& att.getUrl().endsWith("/lineup.png")
						&& att.getType() == AttachmentType.FILE));
	}


	private Team createTeam(String shortName, String name) {
		var team = new Team(name, shortName);
		team.setId(UUID.randomUUID());
		return team;
	}
}
