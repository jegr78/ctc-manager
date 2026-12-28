package org.ctc.sitegen;

import java.util.HexFormat;
import java.security.MessageDigest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Season;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.DriverRankingService;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteGeneratorPublishTest {

	@TempDir
	Path parent;

	private final SeasonRepository seasonRepository = mock(SeasonRepository.class);
	private final StandingsService standingsService = mock(StandingsService.class);
	private final org.ctc.domain.service.TeamStatsService teamStats = mock(org.ctc.domain.service.TeamStatsService.class);
	private final DriverRankingService driverRankingService = mock(DriverRankingService.class);
	private final SiteProperties siteProperties = mock(SiteProperties.class);
	private final TemplateWriter templateWriter = mock(TemplateWriter.class);
	private SiteGeneratorService service;
	private final SeasonPhaseService phases = mock(SeasonPhaseService.class);
	private final IncidentPageGenerator incidents = mock(IncidentPageGenerator.class);
	private final CalendarPageGenerator calendar = mock(CalendarPageGenerator.class);
	private final SignupPageGenerator signup = mock(SignupPageGenerator.class);
	private Path site;
	private final org.ctc.sitegen.publication.SitePublicationService publication = mock(org.ctc.sitegen.publication.SitePublicationService.class);

	@BeforeEach
	void setUp() throws IOException {
		site = Files.createDirectories(parent.resolve("site"));
		Files.writeString(site.resolve("index.html"), "previous");
		lenient().when(siteProperties.getOutputDir()).thenReturn(site.toString());
		lenient().when(seasonRepository.findByActiveTrue()).thenReturn(Optional.empty());
		lenient().when(seasonRepository.findAll()).thenReturn(List.of());
		lenient().when(standingsService.calculateAlltimeStandings(anyList())).thenReturn(List.of());
		lenient().when(driverRankingService.calculateAlltimeRanking(anyList())).thenReturn(List.of());
		service = newService(calendar);
	}

	private SiteGeneratorService newService(CalendarPageGenerator calendarGenerator) {
		return new SiteGeneratorService(seasonRepository, mock(SeasonDriverRepository.class), standingsService, teamStats,
				driverRankingService, mock(org.ctc.domain.service.DriverStatsService.class), mock(PlayoffPageGenerator.class), mock(PlayoffRepository.class),
				mock(SeasonTeamRepository.class), siteProperties, mock(YouTubeScraperService.class),
				phases, templateWriter,
				mock(StandingsPageGenerator.class), mock(DriverRankingPageGenerator.class),
				mock(MatchdaysPageGenerator.class), mock(TeamProfilePageGenerator.class),
				mock(DriverProfilePageGenerator.class), mock(CareerProfilePageGenerator.class), publication, incidents,
				mock(InfoPageGenerator.class), calendarGenerator, signup, mock(StatisticsPageGenerator.class),
				mock(org.ctc.domain.service.PngConverter.class), mock(org.ctc.domain.service.CommunityLinkService.class));
	}

	@Test
	@SuppressWarnings("unchecked")
	void givenPublishedTestAndPhaselessSeasons_whenGenerating_thenCalendarGetsOnlySeasonsWithGeneratedPages() throws Exception {
		// given
		var published = season("Published Season", true);
		var synthetic = season("Test Calendar Preview", true);
		var phaseless = season("Phaseless Season", false);
		when(seasonRepository.findAll()).thenReturn(List.of(published, synthetic, phaseless));
		writePagesForReal();
		var seasons = org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);

		// when
		var result = service.generate();

		// then
		assertThat(result.getErrors()).as("generation errors").isEmpty();
		verify(calendar).generate(any(), seasons.capture(), eq(""), eq(""), any());
		assertThat((java.util.Collection<Season>) seasons.getValue()).as("seasons passed to the calendar")
				.containsExactly(published);
	}

	@Test
	void givenNoSeason_whenGenerating_thenTheSignupPageIsGeneratedAsWell() throws Exception {
		// given
		writePagesForReal();

		// when
		var result = service.generate();

		// then
		assertThat(result.getErrors()).as("generation errors").isEmpty();
		verify(signup).generate(any(), eq(""), eq(""), any());
	}

	@Test
	void givenOneSeasonPastItsClosingTimeAndOneOpen_whenGenerating_thenTheHomePageGetsTheOpenOne() throws Exception {
		// given
		var expired = season("Expired Season", true);
		expired.setSignupOpen(true);
		expired.setSignupClosesAt(java.time.Instant.now().minusSeconds(60));
		var open = season("Open Season", true);
		open.setSignupOpen(true);
		when(seasonRepository.findBySignupOpenTrue()).thenReturn(List.of(expired), List.of(expired, open));
		writePagesForReal();
		var home = org.mockito.ArgumentCaptor.forClass(org.thymeleaf.context.Context.class);

		// when
		service.generate();
		service.generate();

		// then
		verify(templateWriter, org.mockito.Mockito.times(2)).write(eq("site/index"), home.capture(), any(), any(), any(), any());
		assertThat(home.getAllValues()).extracting(context -> context.getVariable("openSignup")).containsExactly(null, open);
	}

	@Test
	void givenADecidedAndAnOpenSeason_whenGenerating_thenTheArchiveNamesTheChampionOfTheDecidedOne() throws Exception {
		// given
		var decided = season("Decided Season", true);
		var open = season("Open Season", true);
		when(seasonRepository.findAll()).thenReturn(List.of(decided, open));
		when(teamStats.champion(decided.getId())).thenReturn(Optional.of(new org.ctc.domain.model.Team("Test Winners", "T-WIN")));
		writePagesForReal();
		var archive = org.mockito.ArgumentCaptor.forClass(org.thymeleaf.context.Context.class);

		// when
		service.generate();

		// then
		verify(templateWriter).write(eq("site/archive"), archive.capture(), any(), any(), any(), any());
		assertThat(archive.getValue().getVariable("seasonEntries")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(SiteGeneratorService.SeasonEntry.class))
				.extracting(entry -> entry.season().getName(), SiteGeneratorService.SeasonEntry::champion)
				.containsExactlyInAnyOrder(org.assertj.core.api.Assertions.tuple("Decided Season", "Test Winners"), org.assertj.core.api.Assertions.tuple("Open Season", null));
		assertThat(archive.getValue().getVariable("seasonEntries")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(SiteGeneratorService.SeasonEntry.class))
				.as("found by the champion").filteredOn(entry -> entry.search().contains("test winners")).hasSize(1);
	}

	@Test
	void givenUnavailableCalendarFeed_whenGenerating_thenCalendarPageIsPublishedWithWarning() throws Exception {
		// given
		var feeds = mock(org.ctc.sitegen.calendar.CalendarFeedService.class);
		when(feeds.load(any())).thenReturn(org.ctc.sitegen.calendar.CalendarFeed.unavailable("feed download failed (HTTP 404)"));
		var calendarProperties = new SiteProperties.Calendar();
		calendarProperties.setIcsUrl("https://calendar.example.org/basic.ics");
		when(siteProperties.getCalendar()).thenReturn(calendarProperties);
		var realCalendar = new CalendarPageGenerator(feeds, mock(org.ctc.sitegen.calendar.CalendarRaceLinks.class),
				siteProperties, templateWriter, java.time.Clock.systemUTC());
		service = newService(realCalendar);
		writePagesForReal();

		// when
		var result = service.generate();

		// then
		assertThat(result.getErrors()).as("generation errors").isEmpty();
		assertThat(site.resolve("calendar.html")).as("published calendar page").exists();
		verify(publication).capture(any());
		assertThat(result.getWarnings()).as("generation warnings")
				.contains("Calendar feed unavailable: feed download failed (HTTP 404)");
	}

	@Test
	void givenPageLinkingTheStylesheet_whenGenerating_thenPublishedLinkCarriesTheStylesheetContentVersion() throws Exception {
		// given
		doAnswer(invocation -> {
			Path file = invocation.getArgument(2);
			Files.writeString(file, "<link rel=\"stylesheet\" href=\"assets/css/style.css\">");
			return null;
		}).when(templateWriter).write(eq("site/index"), any(), any(), any(), any(), any());
		writeOtherPagesForReal();

		// when
		var result = service.generate();

		// then
		assertThat(result.getErrors()).as("generation errors").isEmpty();
		var digest = MessageDigest.getInstance("SHA-256")
				.digest(Files.readAllBytes(site.resolve("assets/css/style.css")));
		assertThat(site.resolve("index.html")).as("published index")
				.hasContent("<link rel=\"stylesheet\" href=\"assets/css/style.css?v="
						+ HexFormat.of().formatHex(digest).substring(0, 10) + "\">");
	}

	private Season season(String name, boolean regular) {
		var season = new Season(name);
		season.setId(UUID.randomUUID());
		season.setYear(2027);
		season.setNumber(1);
		lenient().when(phases.findByType(season.getId(), org.ctc.domain.model.PhaseType.REGULAR))
				.thenReturn(regular ? Optional.of(mock(org.ctc.domain.model.SeasonPhase.class)) : Optional.empty());
		return season;
	}

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void givenSyntheticSeason_whenGenerating_thenIncludeOnlyWithExplicitTestSetting(boolean include) throws Exception {
        var season = new Season("Test Public Preview");
        season.setId(UUID.randomUUID());season.setYear(2027);season.setNumber(1);
        when(seasonRepository.findAll()).thenReturn(List.of(season));
        when(siteProperties.isIncludeTestSeasons()).thenReturn(include);
        when(phases.findByType(season.getId(), org.ctc.domain.model.PhaseType.REGULAR))
                .thenReturn(Optional.of(mock(org.ctc.domain.model.SeasonPhase.class)));
        writePagesForReal();

        var result = service.generate();

        assertThat(result.getErrors()).isEmpty();
        verify(incidents, times(include ? 1 : 0)).generate(any(), any());
    }

	@Test
	void givenGeneratedSite_whenSnapshotCaptureFails_thenPreviousOutputStays() throws Exception {
		writePagesForReal();
		doThrow(new IOException("snapshot unavailable")).when(publication).capture(any());
		var result = service.generate();
		assertThat(result.getErrors()).containsExactly("Generation failed: snapshot unavailable");
		assertThat(site.resolve("index.html")).hasContent("previous");
	}

	@Test
	void givenPublishedSite_whenGenerationSucceeds_thenTheNewSiteReplacesItCompletely() throws Exception {
		// given
		Files.writeString(site.resolve("stale.html"), "stale");
		writePagesForReal();

		// when
		var result = service.generate();

		// then
		assertThat(result.getErrors()).as("generation errors").isEmpty();
		assertThat(site.resolve("index.html")).as("published index").hasContent("site/index");
		assertThat(site.resolve("stale.html")).as("page of the previous site").doesNotExist();
		assertThat(Files.list(parent).map(p -> p.getFileName().toString()).toList())
				.as("entries next to the site").containsExactlyInAnyOrder("site", "site.lock");
	}

	@Test
	void givenPublishedSite_whenAPageFailsMidGeneration_thenThePreviousSiteStaysAndNothingIsLeftOver()
			throws Exception {
		// given
		writePagesForReal();
		doThrow(new IOException("disk full")).when(templateWriter)
				.write(eq("site/archive"), any(), any(), any(), any(), any());

		// when
		var result = service.generate();

		// then
		assertThat(result.getErrors()).as("generation errors").containsExactly("Generation failed: disk full");
		assertThat(site.resolve("index.html")).as("previous index").hasContent("previous");
		assertThat(Files.list(parent).map(p -> p.getFileName().toString()).toList())
				.as("entries next to the site").containsExactlyInAnyOrder("site", "site.lock");
	}

	@Test
	void givenPublishedSite_whenAnIncompleteSiteIsGenerated_thenItIsNotPublished() throws Exception {
		// given
		doAnswer(invocation -> null).when(templateWriter).write(anyString(), any(), any(), any(), any(), any());

		// when
		var result = service.generate();

		// then
		assertThat(result.getErrors()).as("generation errors")
				.containsExactly("Generation failed: Generated site is incomplete: index.html is missing");
		assertThat(site.resolve("index.html")).as("previous index").hasContent("previous");
	}

	@Test
	void givenGenerationInProgress_whenASecondOneStarts_thenItIsRejectedAndTheFirstPublishes() throws Exception {
		// given
		var firstIndexStarted = new CountDownLatch(1);
		var releaseFirst = new CountDownLatch(1);
		doAnswer(invocation -> {
			firstIndexStarted.countDown();
			releaseFirst.await(10, TimeUnit.SECONDS);
			Files.writeString(invocation.getArgument(2), "site/index");
			return null;
		}).when(templateWriter).write(eq("site/index"), any(), any(), any(), any(), any());
		writeOtherPagesForReal();
		var pool = Executors.newSingleThreadExecutor();
		var first = pool.submit(service::generate);
		assertThat(firstIndexStarted.await(10, TimeUnit.SECONDS)).as("first generation reached the index").isTrue();

		// when
		var second = service.generate();
		releaseFirst.countDown();

		// then
		assertThat(second.getErrors()).as("second generation errors")
				.containsExactly("A site generation is already running. Try again when it has finished.");
		assertThat(first.get(10, TimeUnit.SECONDS).getErrors()).as("first generation errors").isEmpty();
		pool.shutdown();
		assertThat(site.resolve("index.html")).as("published index").hasContent("site/index");
	}

	@Test
	void givenAnotherProcessHoldsTheSiteLock_whenGenerated_thenItIsRejectedAndTheSiteStays() throws Exception {
		// given
		writePagesForReal();
		try (var channel = FileChannel.open(parent.resolve("site.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
		     var lock = channel.lock()) {

			// when
			var result = service.generate();

			// then
			assertThat(result.getErrors()).as("generation errors")
					.containsExactly("A site generation is already running. Try again when it has finished.");
		}
		assertThat(site.resolve("index.html")).as("previous index").hasContent("previous");
	}

	@Test
	void givenOutputDirectoryContainingTheUploads_whenGenerated_thenRefusedBeforeTouchingIt() throws Exception {
		// given
		service.setUploadDir(site.resolve("uploads").toString());
		writePagesForReal();

		// when
		var result = service.generate();

		// then
		assertThat(result.getErrors()).as("generation errors").singleElement().asString()
				.startsWith("Generation failed: Refusing to publish to " + site);
		assertThat(site.resolve("index.html")).as("previous index").hasContent("previous");
		assertThat(Files.list(parent).map(p -> p.getFileName().toString()).toList())
				.as("entries next to the site").containsExactly("site");
	}

	@Test
	void givenPublishInterruptedBetweenItsRenames_whenGeneratedAgainAndFailing_thenThePreviousSiteIsBack() throws Exception {
		// given
		Files.move(site, parent.resolve("site.previous"));
		writePagesForReal();
		doThrow(new IOException("disk full")).when(templateWriter)
				.write(eq("site/archive"), any(), any(), any(), any(), any());

		// when
		service.generate();

		// then
		assertThat(site.resolve("index.html")).as("restored index").hasContent("previous");
	}

	@Test
	void givenStagingLeftByACrashedRun_whenGenerated_thenItIsRemoved() throws Exception {
		// given
		Files.createDirectories(parent.resolve("site.generating-crashed"));
		writePagesForReal();

		// when
		var result = service.generate();

		// then
		assertThat(result.getErrors()).as("generation errors").isEmpty();
		assertThat(parent.resolve("site.generating-crashed")).as("stale staging").doesNotExist();
	}

	@Test
	void givenOutputOnAnotherFileStore_whenCopiedIn_thenItHoldsExactlyTheNewSite() throws Exception {
		// given
		Path staging = Files.createDirectories(parent.resolve("staging"));
		Files.createDirectories(staging.resolve("season/a"));
		Files.writeString(staging.resolve("index.html"), "new");
		Files.writeString(staging.resolve("season/a/team.html"), "team");
		Files.createDirectories(site.resolve("season/old"));
		Files.writeString(site.resolve("season/old/stale.html"), "stale");

		// when
		SiteGeneratorService.copyInto(staging, site);

		// then
		assertThat(site.resolve("index.html")).as("replaced page").hasContent("new");
		assertThat(site.resolve("season/a/team.html")).as("new nested page").hasContent("team");
		assertThat(site.resolve("season/old")).as("directory of the previous site").doesNotExist();
	}

	private void writePagesForReal() throws IOException {
		doAnswer(invocation -> {
			Path file = invocation.getArgument(2);
			Files.writeString(file, (String) invocation.getArgument(0));
			return null;
		}).when(templateWriter).write(anyString(), any(), any(), any(), any(), any());
	}

	private void writeOtherPagesForReal() throws IOException {
		doAnswer(invocation -> {
			Path file = invocation.getArgument(2);
			Files.writeString(file, (String) invocation.getArgument(0));
			return null;
		}).when(templateWriter).write(eq("site/archive"), any(), any(), any(), any(), any());
	}
}
