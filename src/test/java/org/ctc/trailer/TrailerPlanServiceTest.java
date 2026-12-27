package org.ctc.trailer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.admin.dto.MatchdayGraphicData;
import org.ctc.admin.service.MatchdayOverviewGraphicService;
import org.ctc.admin.service.PlayoffRoundOverviewGraphicService;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PlayoffRoundRepository;
import org.ctc.domain.service.CatalogImageService;
import org.ctc.domain.service.MusicLibraryService;
import org.ctc.domain.service.PhaseTestFixtures;
import org.ctc.media.cutout.CutoutModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TrailerPlanServiceTest {

    final MatchdayRepository matchdays = mock(MatchdayRepository.class);
    final PlayoffRoundRepository rounds = mock(PlayoffRoundRepository.class);
    final MatchdayOverviewGraphicService matchdayOverview = mock(MatchdayOverviewGraphicService.class);
    final PlayoffRoundOverviewGraphicService roundOverview = mock(PlayoffRoundOverviewGraphicService.class);
    final CatalogImageService gallery = mock(CatalogImageService.class);
    final MusicLibraryService music = mock(MusicLibraryService.class);
    final CutoutModel model = mock(CutoutModel.class);
    final org.ctc.domain.service.FileStorageService files = mock(org.ctc.domain.service.FileStorageService.class);
    final TrailerPlanService service = new TrailerPlanService(matchdays, rounds, matchdayOverview, roundOverview,
            gallery, music, model, files);

    Matchday matchday;
    Track spa;
    Track fuji;
    Car gtr;
    final List<MatchdayGraphicData.MatchGraphicRow> rows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        var season = new Season("Test_Trailer Season");
        season.setId(UUID.randomUUID());
        matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "Test_Trailer MD1", 0);
        matchday.setId(UUID.randomUUID());
        when(matchdays.findById(matchday.getId())).thenReturn(Optional.of(matchday));
        when(matchdayOverview.prepareBaseContext(matchday)).thenAnswer(inv ->
                new MatchdayGraphicData("Test_Trailer MD1", "Test_Trailer Season", "2027", "logo", "font", List.copyOf(rows)));
        spa = track("Circuit de Spa-Francorchamps", "SPA");
        fuji = track("Fuji International Speedway", null);
        gtr = car("Nissan", "GT-R NISMO GT3 '18");
        lenient().when(music.list()).thenReturn(List.of(new MusicTrack()));
        lenient().when(model.isAvailable()).thenReturn(true);
        lenient().when(files.exists(any())).thenAnswer(call -> call.getArgument(0) != null);
        lenient().when(gallery.firstTrackImage(any(), any())).thenReturn(Optional.of(stored(new TrackImage())));
        lenient().when(gallery.firstCarImage(any(), any())).thenReturn(Optional.of(stored(new CarImage())));
    }

    @Test
    void givenTwoLegsWithEqualContentFingerprint_whenPlan_thenOneSceneWithLegs1And2() {
        // given
        var match = match("HOM", "AWY");
        race(match, spa, gtr, "S01");
        race(match, spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.races()).singleElement().satisfies(scene -> {
            assertThat(scene.legNumbers()).containsExactly(1, 2);
            assertThat(scene.groupName()).as("group of merged legs").isEqualTo("Test Group 1");
            assertThat(scene.trackShortName()).isEqualTo("SPA");
            assertThat(scene.carName()).isEqualTo("GT-R NISMO GT3 '18");
            assertThat(scene.homeStanding()).isEqualTo("P1 · 1-0-0");
            assertThat(scene.awayStanding()).isEqualTo("P2 · 0-1-0");
        });
        assertThat(plan.blockers()).isEmpty();
    }

    @Test
    void givenUndatedLegsInDatabaseOrder_whenPlan_thenTheBlockersNumberThemInTheSharedLegOrder() {
        // given
        var match = match("HOM", "AWY");
        var databaseFirst = race(match, spa, gtr, "S01");
        var databaseSecond = race(match, spa, gtr, "S01");
        databaseFirst.getSettings().setInitialFuel(null);
        databaseSecond.getSettings().setInitialFuel(null);
        databaseFirst.setId(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        databaseSecond.setId(UUID.fromString("ff000000-0000-0000-0000-000000000001"));

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).as("leg numbers").filteredOn(item -> item.message().endsWith("is missing: Initial Fuel"))
                .extracting(item -> item.message() + " " + item.fixUrl()).containsExactly(
                        "Setup of HOM vs AWY race 1 is missing: Initial Fuel /admin/races/" + databaseSecond.getId() + "/edit",
                        "Setup of HOM vs AWY race 2 is missing: Initial Fuel /admin/races/" + databaseFirst.getId() + "/edit");
    }

    @Test
    void givenTwoLegsWithDifferentTrack_whenPlan_thenTwoScenes() {
        // given
        var match = match("HOM", "AWY");
        race(match, spa, gtr, "S01");
        race(match, fuji, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.races()).extracting(TrailerRaceScene::legNumbers).containsExactly(List.of(1), List.of(2));
        assertThat(plan.races().get(1).trackShortName()).as("no short name stored").isNull();
    }

    @Test
    void givenByeMatch_whenPlan_thenExcluded() {
        // given
        race(match("HOM", "AWY"), spa, gtr, "S01");
        var bye = match("BYE", "NONE");
        bye.setBye(true);
        race(bye, spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.races()).hasSize(1);
    }

    @Test
    void givenMatchWithoutOpponent_whenChecklist_thenTheTrailerWaitsForIt() {
        // given
        race(match("HOM", "AWY"), spa, gtr, "S01");
        var open = match("LON", "NONE");
        open.setAwayTeam(null);
        race(open, spa, gtr, "S01");

        // when
        var checklist = service.checklist(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(checklist.races()).as("the pairing without an opponent has no scene").hasSize(1);
        assertThat(checklist.blockers()).as("the trailer waits for every pairing")
                .containsExactly(new TrailerChecklistItem("Opponent of LON is not set", "/admin/matches/" + open.getId()));
    }

    @Test
    void givenPairingWithoutRaces_whenChecklist_thenTheTrailerWaitsForIt() {
        // given
        race(match("HOM", "AWY"), spa, gtr, "S01");
        match("TWO", "THR");

        // when
        var checklist = service.checklist(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(checklist.blockers()).extracting(TrailerChecklistItem::message).containsExactly("TWO vs THR has no races");
    }

    @Test
    void givenPlayoffRoundWaitingForTeams_whenChecklist_thenEveryOpenPairingBlocks() {
        // given
        var playoff = new org.ctc.domain.model.Playoff();
        playoff.setId(UUID.randomUUID());
        playoff.setName("Test_Trailer Playoff");
        playoff.setPhase(org.ctc.domain.service.PhaseTestFixtures.regularPhase(new org.ctc.domain.model.Season("Test_Trailer Season", 2027, 1), null, null));
        var round = new org.ctc.domain.model.PlayoffRound();
        round.setId(UUID.randomUUID());
        round.setPlayoff(playoff);
        var half = new org.ctc.domain.model.PlayoffMatchup();
        half.setTeam2(new Team("Test_LON", "LON"));
        var bye = new org.ctc.domain.model.PlayoffMatchup();
        bye.setBye(true);
        var notPlayed = new org.ctc.domain.model.PlayoffMatchup();
        notPlayed.setTeam1(new Team("Test_HOM", "HOM"));
        notPlayed.setTeam2(new Team("Test_AWY", "AWY"));
        notPlayed.setNotPlayed(true);
        round.getMatchups().addAll(List.of(half, new org.ctc.domain.model.PlayoffMatchup(), bye, notPlayed));
        when(rounds.findById(round.getId())).thenReturn(Optional.of(round));

        // when
        var checklist = service.checklist(new TrailerScope.PlayoffRoundScope(round.getId()));

        // then
        String fix = "/admin/playoffs/" + playoff.getId();
        assertThat(checklist.blockers()).containsExactly(new TrailerChecklistItem("Opponent of LON is not set", fix),
                new TrailerChecklistItem("A pairing has no teams yet", fix));
    }

    @Test
    void givenOnlyByes_whenPlan_thenBlocker() {
        // given
        var bye = match("BYE", "NONE");
        bye.setBye(true);

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).extracting(TrailerChecklistItem::message).containsExactly("No races to show");
    }

    @Test
    void givenRaceWithoutResultOrPublication_whenASettingIsMissing_thenOnlyThatBlocks() {
        // given
        var match = match("HOM", "AWY");
        race(match, spa, gtr, "S01");
        var second = race(match, spa, gtr, "S01");
        second.getSettings().setWeather(null);

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).singleElement().satisfies(item -> {
            assertThat(item.message()).isEqualTo("Setup of HOM vs AWY race 2 is missing: Weather");
            assertThat(item.fixUrl()).isEqualTo("/admin/races/" + second.getId() + "/edit");
        });
    }

    @Test
    void givenTrackWithoutBackgroundLayoutOrLogo_whenPlan_thenThreeBlockersWithEditorLinks() {
        // given
        spa.setImageUrl(null);
        when(gallery.firstTrackImage(spa.getId(), TrackImageKind.BACKGROUND)).thenReturn(Optional.empty());
        when(gallery.firstTrackImage(spa.getId(), TrackImageKind.LAYOUT)).thenReturn(Optional.empty());
        race(match("HOM", "AWY"), spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).extracting(TrailerChecklistItem::message).containsExactly(
                "Track Circuit de Spa-Francorchamps has no logo",
                "Track Circuit de Spa-Francorchamps has no background image",
                "Track Circuit de Spa-Francorchamps has no layout map");
        assertThat(plan.blockers()).extracting(TrailerChecklistItem::fixUrl)
                .containsOnly("/admin/tracks/" + spa.getId() + "/edit#track-images");
    }

    @Test
    void givenCarWithoutStudioOrCutout_whenPlan_thenBlocker() {
        // given
        when(gallery.firstCarImage(gtr.getId(), CarImageKind.CUTOUT)).thenReturn(Optional.empty());
        when(gallery.firstCarImage(gtr.getId(), CarImageKind.STUDIO)).thenReturn(Optional.empty());
        race(match("HOM", "AWY"), spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).singleElement().satisfies(item -> {
            assertThat(item.message()).isEqualTo("Car Nissan GT-R NISMO GT3 '18 has no studio image or cutout");
            assertThat(item.fixUrl()).isEqualTo("/admin/cars/" + gtr.getId() + "/edit#car-images");
        });
    }

    @Test
    void givenRaceWithoutCarOrTrack_whenPlan_thenBlockerInsteadOfFailure() {
        // given
        race(match("HOM", "AWY"), null, null, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).extracting(TrailerChecklistItem::message)
                .contains("Setup of HOM vs AWY is missing: Track, Car");
        assertThat(plan.races()).isEmpty();
    }

    @Test
    void givenBackgroundRowWhoseFileIsMissing_whenPlan_thenBlocker() {
        // given
        var background = new TrackImage();
        background.setImagePath("/uploads/track-images/spa/missing.jpg");
        when(gallery.firstTrackImage(spa.getId(), TrackImageKind.BACKGROUND)).thenReturn(Optional.of(background));
        when(files.exists("/uploads/track-images/spa/missing.jpg")).thenReturn(false);
        race(match("HOM", "AWY"), spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).extracting(TrailerChecklistItem::message)
                .containsExactly("Track Circuit de Spa-Francorchamps has no background image");
    }

    @Test
    void givenWalkoverPairing_whenPlan_thenSkippedWithoutBlocker() {
        // given
        var walkover = match("HOM", "AWY");
        walkover.setWalkoverTeam(walkover.getAwayTeam());
        race(walkover, null, null, "S01");
        race(match("TWO", "THR"), spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).isEmpty();
        assertThat(plan.races()).extracting(TrailerRaceScene::pairingLabel).containsExactly("TWO vs THR");
    }

    @Test
    void givenMatchday_whenChecklist_thenSameBlockersWithoutBuildingTheOverview() {
        // given
        race(match("HOM", "AWY"), spa, gtr, "S01").getSettings().setNumberOfLaps(null);
        race(match("TWO", "THR"), spa, gtr, "S01");

        // when
        var checklist = service.checklist(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(checklist.blockers()).extracting(TrailerChecklistItem::message)
                .containsExactly("Setup of HOM vs AWY is missing: Number of Laps");
        assertThat(checklist.races()).hasSize(1);
        verify(matchdayOverview, never()).prepareBaseContext(any(org.ctc.domain.model.Matchday.class));
    }

    @Test
    void givenNewRaceWithoutSettings_whenPlan_thenTheBlockerNamesEveryOpenSetting() {
        // given
        race(match("HOM", "AWY"), spa, gtr, "S01").setSettings(null);

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).extracting(TrailerChecklistItem::message).contains(
                "Setup of HOM vs AWY is missing: Number of Laps, Required Pit Stops, Tyre Wear Multiplier, "
                        + "Fuel Consumption Multiplier, Initial Fuel, Refueling Speed, Time of Day, Time Progression, Weather, "
                        + "Available Tyres, Mandatory Tyres");
        assertThat(plan.races()).isEmpty();
    }

    @Test
    void givenSeasonThatRacesByTime_whenTheDistanceIsMissing_thenTheBlockerNamesMinutes() {
        // given
        matchday.getSeason().setRaceDistanceUnit(org.ctc.domain.model.RaceDistanceUnit.MINUTES);
        race(match("HOM", "AWY"), spa, gtr, "S01").getSettings().setNumberOfLaps(null);
        race(match("TWO", "THR"), spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).extracting(TrailerChecklistItem::message)
                .contains("Setup of HOM vs AWY is missing: Race Duration (minutes)");
        assertThat(plan.races()).singleElement().satisfies(scene ->
                assertThat(scene.distanceUnit()).isEqualTo(org.ctc.domain.model.RaceDistanceUnit.MINUTES));
    }

    @Test
    void givenCarWithoutSceneImage_whenPlan_thenBlocker() {
        // given
        when(gallery.firstCarImage(gtr.getId(), CarImageKind.SCENE)).thenReturn(Optional.empty());
        race(match("HOM", "AWY"), spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).singleElement().satisfies(item -> {
            assertThat(item.message()).isEqualTo("Car Nissan GT-R NISMO GT3 '18 has no scene image");
            assertThat(item.fixUrl()).isEqualTo("/admin/cars/" + gtr.getId() + "/edit#car-images");
        });
    }

    @Test
    void givenCarWithStudioOnly_whenPlan_thenInCarsNeedingCutoutAndNoBlocker() {
        // given
        when(gallery.firstCarImage(gtr.getId(), CarImageKind.CUTOUT)).thenReturn(Optional.empty());
        race(match("HOM", "AWY"), spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.carsNeedingCutout()).containsExactly(gtr.getId());
        assertThat(plan.blockers()).isEmpty();
    }

    @Test
    void givenCarsNeedingCutoutAndModelMissing_whenPlan_thenBlocker() {
        // given
        when(gallery.firstCarImage(gtr.getId(), CarImageKind.CUTOUT)).thenReturn(Optional.empty());
        when(model.isAvailable()).thenReturn(false);
        race(match("HOM", "AWY"), spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).extracting(TrailerChecklistItem::message).containsExactly("Cutout model not installed");
    }

    @Test
    void givenEmptyMusicLibrary_whenPlan_thenBlockerWithMusicLink() {
        // given
        when(music.list()).thenReturn(List.of());
        race(match("HOM", "AWY"), spa, gtr, "S01");

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(plan.blockers()).singleElement().satisfies(item -> {
            assertThat(item.message()).isEqualTo("No music in the library");
            assertThat(item.fixUrl()).isEqualTo("/admin/music");
        });
    }

    @Test
    void givenSixMatchesIdenticalLegs_whenEstimatedLength_then2m05s() {
        // given
        for (int i = 0; i < 6; i++) {
            var match = match("H" + i, "A" + i);
            race(match, spa, gtr, "S01");
            race(match, spa, gtr, "S01");
        }

        // when
        var plan = service.plan(new TrailerScope.MatchdayScope(matchday.getId()));

        // then
        assertThat(service.estimatedLength(plan)).isEqualTo(Duration.ofSeconds(125));
    }

    @Test
    void givenNoSeedAndNoRecord_whenStanding_thenNull() {
        // when / then
        assertThat(TrailerPlanService.standing("SEED ", 0, "—")).isNull();
        assertThat(TrailerPlanService.standing("SEED ", 3, "—")).isEqualTo("SEED 3");
        assertThat(TrailerPlanService.standing("P", 0, "2-1-0")).isEqualTo("2-1-0");
    }

    private Match match(String home, String away) {
        var homeTeam = new Team("Test_" + home, home);
        homeTeam.setId(UUID.randomUUID());
        var awayTeam = new Team("Test_" + away, away);
        awayTeam.setId(UUID.randomUUID());
        var match = new Match(matchday, homeTeam, awayTeam);
        match.setId(UUID.randomUUID());
        matchday.getMatches().add(match);
        rows.add(new MatchdayGraphicData.MatchGraphicRow("Test_" + home, home, "logo-" + home, "#000", "#111", "#222", 1, "1-0-0",
                "Test_" + away, away, "logo-" + away, "#000", "#111", "#222", 2, "0-1-0", null, null, null, match.getId(), "Test Group 1"));
        return match;
    }

    private Race race(Match match, Track track, Car car, String weather) {
        var race = new Race();
        race.setId(new UUID(match.getRaces().size(), 1));
        race.setMatchday(matchday);
        race.setMatch(match);
        race.setTrack(track);
        race.setCar(car);
        var settings = new RaceSettings(race);
        race.setSettings(settings);
        new RaceSettingsValues(12, 2, 3, 4, "Default", 1, TimeProgressionMode.MULTIPLIER, 1, weather, "Afternoon", "RS", "None")
                .applyTo(settings);
        match.getRaces().add(race);
        return race;
    }

    private static <T extends org.ctc.domain.model.GalleryImage> T stored(T image) {
        if (image instanceof TrackImage track) track.setImagePath("/uploads/track-images/x/image.jpg");
        if (image instanceof CarImage car) car.setImagePath("/uploads/car-images/x/image.jpg");
        return image;
    }

    private Track track(String name, String shortName) {
        var track = new Track(name);
        track.setId(UUID.randomUUID());
        track.setDisplayShortName(shortName);
        track.setImageUrl("/uploads/tracks/" + track.getId() + "/logo.png");
        return track;
    }

    private Car car(String manufacturer, String name) {
        var car = new Car(manufacturer, name);
        car.setId(UUID.randomUUID());
        return car;
    }
}
