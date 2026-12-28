package org.ctc.dataimport;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.dataimport.LobbySettingsImportService.Entry;
import org.ctc.dataimport.LobbySettingsImportService.Field;
import org.ctc.dataimport.LobbySettingsImportService.Selection;
import org.ctc.dataimport.exception.PermissionGoogleApiException;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.CarPoolMode;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceDistanceUnit;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.TimeProgressionMode;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.TrackRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class LobbySettingsImportIT {

    private static final Instant START = Instant.parse("2025-03-01T19:00:00Z");

    @MockitoBean private GoogleSheetsService sheets;
    @Autowired private LobbySettingsImportService imports;
    @Autowired private TestHelper helper;
    @Autowired private RaceRepository races;
    @Autowired private CarRepository cars;
    @Autowired private TrackRepository tracks;
    @Autowired private jakarta.persistence.EntityManager entities;
    @Autowired private MockMvc mvc;
    @Autowired private org.ctc.domain.service.PlayoffService playoffs;
    private Season season;
    private Race first;
    private Race second;
    private Car car;
    private Track track;
    private String room;

    @BeforeEach
    void setUp() {
        season = helper.createSeason("Test Lobby Import");
        car = cars.save(new Car("Test Lobby", "NSX GT500 '08"));
        track = tracks.save(new Track("Test Ring - B Reverse"));
        season.getCars().add(car);
        season.getTracks().add(track);
        var day = helper.createMatchdayInRegularPhase(season, "MD 1", 1);
        var home = helper.createTeam("Test Lobby Home", "T-LSA");
        var away = helper.createTeam("Test Lobby Away", "T-LSB");
        var match = helper.createMatch(day, home, away);
        first = race(match, START);
        room = "CTC - " + season.getYear() + " - MD1 - T-LSB vs. T-LSA";
        when(sheets.extractSpreadsheetId(anyString())).thenAnswer(call -> call.getArgument(0));
        when(sheets.isAvailable()).thenReturn(true);
    }

    private Race race(org.ctc.domain.model.Match match, Instant start) {
        var race = helper.createRace(match.getMatchday(), match);
        race.setDateTime(start);
        match.getRaces().add(race);
        return races.save(race);
    }

    private void workbook(String id, String tab, String... changes) throws Exception {
        when(sheets.getSheetNames(id)).thenReturn(List.of(tab));
        when(sheets.readColumns(eq(id), eq(List.of(tab)), any())).thenReturn(List.of(LobbySheetTest.rows(room, changes)));
    }

    private Entry only(String links) {
        entities.flush();
        var preview = imports.preview(season.getId(), links);
        assertThat(preview.problems()).isEmpty();
        assertThat(preview.entries()).hasSize(1);
        return preview.entries().getFirst();
    }

    private static Selection select(Entry entry, UUID raceId) {
        return new Selection(entry.spreadsheetId(), entry.tab(), entry.fingerprint(), raceId);
    }

    private Race stored(Race race) { return races.findById(race.getId()).orElseThrow(); }

    @Test
    void givenSheetOfAMatchWithOneRace_whenSaving_thenItFillsTheRaceAndKeepsItsStart() throws Exception {
        // given
        workbook("one", "Test Lobby NSX GT500 '08 (Gr.2)");

        // when
        var entry = only("one");
        var outcome = imports.save(season.getId(), List.of(select(entry, entry.raceId()))).getFirst();

        // then
        assertThat(entry.raceId()).isEqualTo(first.getId());
        assertThat(entry.fields()).contains(new Field("Weather", "Preset S06 (Humid, Cloudless and Pleasant)"), new Field("Race distance", "21 laps"));
        assertThat(entry.open()).containsExactly("Mandatory pit stops", "Start time");
        assertThat(outcome.saved()).as(outcome.message()).isTrue();
        var race = stored(first);
        assertThat(race.getDateTime()).isEqualTo(START);
        assertThat(race.getCar().getId()).isEqualTo(car.getId());
        assertThat(race.getTrack().getId()).isEqualTo(track.getId());
        assertThat(race.getSettings().getWeather()).isEqualTo("Preset S06");
        assertThat(race.getSettings().getNumberOfLaps()).isEqualTo(21);
        assertThat(race.getSettings().getTimeProgressionMultiplier()).isEqualTo(2);
        assertThat(race.getSettings().getAvailableTyres()).isEqualTo("RS, RM, RH, I, W");
        assertThat(race.getSettings().getNumberOfRequiredPitStops()).as("not in the sheet").isNull();
    }

    @Test
    void givenValuesTheSheetDoesNotState_whenSaving_thenTheRaceKeepsItsOwn() throws Exception {
        // given
        var settings = helper.completeRaceSettings(first);
        settings.setNumberOfRequiredPitStops(3);
        settings.setTimeOfDay("Dawn");
        settings.setTimeProgressionMode(TimeProgressionMode.EQUAL_CONDITIONS);
        settings.setTimeProgressionMultiplier(null);
        settings.setNumberOfLaps(7);
        first.setSettings(settings);
        first.setCar(car);
        workbook("one", "Sheet1", "Time ot the Day|--", "Variable Time Speed Rate|--", "No. of Laps|--", "Time Limit|30 Minute(s)");

        // when
        var entry = only("one");
        var outcome = imports.save(season.getId(), List.of(select(entry, first.getId()))).getFirst();

        // then
        assertThat(entry.open()).contains("Time of day", "Time progression",
                "Car: the tab \"Sheet1\" is not exactly one car of this season",
                "Race distance: the sheet states 30 minutes, this season races by laps");
        assertThat(entry.fields()).filteredOn(field -> field.current() != null).extracting(Field::label).contains("Weather");
        assertThat(outcome.saved()).as(outcome.message()).isTrue();
        var race = stored(first);
        assertThat(race.getCar().getId()).isEqualTo(car.getId());
        assertThat(race.getSettings().getNumberOfRequiredPitStops()).isEqualTo(3);
        assertThat(race.getSettings().getTimeOfDay()).isEqualTo("Dawn");
        assertThat(race.getSettings().getTimeProgressionMode()).isEqualTo(TimeProgressionMode.EQUAL_CONDITIONS);
        assertThat(race.getSettings().getNumberOfLaps()).as("minutes never become laps").isEqualTo(7);
        assertThat(race.getSettings().getWeather()).isEqualTo("Preset S06");
    }

    @Test
    void givenTwoRacesWithSeparateQualifying_whenPreviewing_thenEveryRaceTabLeadsToItsRace() throws Exception {
        // given
        season.setRaceDistanceUnit(RaceDistanceUnit.MINUTES);
        second = race(first.getMatch(), START.plusSeconds(3600));
        when(sheets.getSheetNames("two")).thenReturn(List.of("Quali Race 1", "Race 1", "Quali Race 2", "Race 2"));
        var rows = LobbySheetTest.rows(room, "No. of Laps|--", "Time Limit|30 Minute(s)", "Track|Test Ring Layout B Full Course Reverse");
        when(sheets.readColumns(eq("two"), eq(List.of("Race 1", "Race 2")), any())).thenReturn(List.of(rows, rows));
        entities.flush();

        // when
        when(sheets.extractSpreadsheetId(anyString())).thenReturn("two");
        var preview = imports.preview(season.getId(), "two#gid=1\ntwo#gid=2\n");

        // then
        assertThat(preview.entries()).extracting(Entry::tab).containsExactly("Race 1", "Race 2");
        assertThat(preview.entries()).extracting(Entry::raceId).containsExactly(first.getId(), second.getId());
        assertThat(preview.entries().getFirst().fields())
                .contains(new Field("Race distance", "30 minutes"), new Field("Track", "Test Ring - B Reverse"));
        assertThat(preview.entries().getFirst().open()).contains("Car");
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "QF - T-LSA vs. T-LSB; 1; 4", "SF - T-LSB vs. T-LSA; 1; 2", "Final - T-LSA vs. T-LSB; 1; 1", "PM - T-LSA vs. T-LSB; 5; 2",
            "3rd Place Final - T-LSA vs. T-LSB; 3; 1", "7th Place Match - T-LSA vs. T-LSB; 7; 1"})
    void givenRoomOfABracketMatch_whenPreviewing_thenItsRoundAndTeamsLeadToTheRace(String name, int bestPlace, int matchups) throws Exception {
        // given
        var expected = bracketRace(bracket(1), bestPlace, matchups, START.plusSeconds(86400));
        room = "CTC - " + season.getYear() + " - " + name;
        workbook("one", "Sheet1");

        // when / then
        assertThat(only("one").raceId()).isEqualTo(expected.getId());
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {"SF - T-LSA vs. T-LSB; 1; 4; the teams met in another round", "PM - T-LSA vs. T-LSB; 1; 4; the match is no placement match",
            "Showdown - T-LSA vs. T-LSB; 1; 1; the round has no known name", "SF - T-LSA vs. T-XYZ; 1; 2; one team did not play"})
    void givenRoomThatFitsNoBracketMatch_whenPreviewing_thenNothingIsGuessed(String name, int bestPlace, int matchups, String why) throws Exception {
        // given
        bracketRace(bracket(1), bestPlace, matchups, START.plusSeconds(86400));
        room = "CTC - " + season.getYear() + " - " + name;
        workbook("one", "Sheet1");

        // when / then
        assertThat(only("one").raceId()).as(why).isNull();
    }

    @Test
    void givenTwoPlacementMatchesOfTheSameTeams_whenPreviewing_thenOnlyTheExactPlaceIsMatched() throws Exception {
        // given
        var bracket = bracket(1);
        bracketRace(bracket, 5, 2, START.plusSeconds(86400));
        var fifth = bracketRace(bracket, 5, 1, START.plusSeconds(90000));
        workbook("any", "Sheet1", "Room Name|CTC - " + season.getYear() + " - PM - T-LSA vs. T-LSB");
        workbook("fifth", "Sheet1", "Room Name|CTC - " + season.getYear() + " - 5th Place Final - T-LSA vs. T-LSB");

        // when / then
        assertThat(only("any").raceId()).as("two placement matches fit").isNull();
        assertThat(only("fifth").raceId()).isEqualTo(fifth.getId());
    }

    @ParameterizedTest
    @CsvSource({"SF - T-LSA vs. T-LSB - Race 2, Sheet1", "SF - T-LSA vs. T-LSB, Race 2", "Semifinal 1 - T-LSA vs. T-LSB - Race 2, Sheet1"})
    void givenBracketMatchWithTwoRaces_whenPreviewing_thenTheNumberSelectsTheRace(String name, String tab) throws Exception {
        // given
        var bracket = bracket(2);
        bracketRace(bracket, 1, 2, START.plusSeconds(86400));
        second = bracketRace(bracket, 1, 2, START.plusSeconds(90000));
        room = "CTC - " + season.getYear() + " - " + name;
        workbook("one", tab);

        // when / then
        assertThat(only("one").raceId()).isEqualTo(second.getId());
    }

    @ParameterizedTest
    @CsvSource({"SF - T-LSA vs. T-LSB - Race 2, Race 1", "Semifinal 1 - Race 1 - T-LSA vs. T-LSB, Race 2"})
    void givenTabAndRoomWithDifferentRaceNumbers_whenPreviewing_thenNothingIsSelectedAndTheReasonNamesBoth(String name, String tab) throws Exception {
        // given
        var bracket = bracket(2);
        bracketRace(bracket, 1, 2, START.plusSeconds(86400));
        bracketRace(bracket, 1, 2, START.plusSeconds(90000));
        room = "CTC - " + season.getYear() + " - " + name;
        workbook("one", tab);

        // when
        var entry = only("one");

        // then
        assertThat(entry.raceId()).isNull();
        assertThat(entry.reason()).contains("race 1").contains("race 2");
    }

    @Test
    void givenMatchdaysThatDifferOnlyInTheRaceNumber_whenPreviewing_thenTheExactNameLeadsToItsRace() throws Exception {
        // given
        first.getMatchday().setLabel("Sprint - Race 1");
        var other = helper.createMatchdayInRegularPhase(season, "Sprint - Race 2", 2);
        second = race(helper.createMatch(other, first.getHomeTeam(), first.getAwayTeam()), START.plusSeconds(3600));
        workbook("one", "Sheet1", "Room Name|CTC - " + season.getYear() + " - Sprint - Race 2 - T-LSA vs. T-LSB");
        workbook("two", "Race 1", "Room Name|CTC - " + season.getYear() + " - Sprint - Race 1 - T-LSA vs. T-LSB");

        // when / then
        assertThat(only("one").raceId()).isEqualTo(second.getId());
        assertThat(only("two").raceId()).isEqualTo(first.getId());
    }

    @ParameterizedTest
    @CsvSource({"Sprint - Race 1, Sheet1", "Sprint, Race 1", "Sprint, Sheet1"})
    void givenOnlyTheMatchdayOfAnotherRace_whenPreviewing_thenNothingIsSelected(String name, String tab) throws Exception {
        // given
        first.getMatchday().setLabel("Sprint - Race 2");
        room = "CTC - " + season.getYear() + " - " + name + " - T-LSA vs. T-LSB";
        workbook("one", tab);

        // when / then
        assertThat(only("one").raceId()).isNull();
    }

    @Test
    void givenRoomWithoutSpaceBeforeTheDash_whenPreviewing_thenItLeadsToTheRace() throws Exception {
        // given
        room = "CTC - " + season.getYear() + " - MD1- T-LSA vs. T-LSB";
        workbook("one", "Sheet1");

        // when / then
        assertThat(only("one").raceId()).isEqualTo(first.getId());
    }

    @Test
    void givenUnknownWeatherMethod_whenPreviewing_thenTheSheetTextIsNamed() throws Exception {
        // given
        workbook("one", "Sheet1", "Weather Selection Method|Random Weather");

        // when / then
        assertThat(only("one").open()).contains("Weather: the sheet states the unknown selection method \"Random Weather\"");
    }

    private org.ctc.domain.model.Playoff bracket(int legs) {
        return playoffs.createBracket(season.getId(), new org.ctc.domain.service.PlayoffService.BracketSetup(org.ctc.domain.model.PhaseType.PLAYOFF,
                "Test Playoff", 8, 1, org.ctc.domain.model.PlacementMatches.ALL, legs, null, null, null, null, null, null, false));
    }

    private Race bracketRace(org.ctc.domain.model.Playoff bracket, int bestPlace, int matchups, Instant start) {
        var matchup = bracket.getRounds().stream().filter(round -> round.getBestPlace() == bestPlace && round.getMatchups().size() == matchups)
                .findFirst().orElseThrow().getMatchups().getFirst();
        matchup.setTeam1(first.getHomeTeam());
        matchup.setTeam2(first.getAwayTeam());
        return playoffs.addRaceToMatchup(matchup.getId(), null, null, start);
    }

    @ParameterizedTest
    @CsvSource({"Places 9-12 - Match 2 - Race 2, Race 2", "Places 9-16 2, Race 2", "Places 9-12 - Match 2 - Race 2, Settings"})
    void givenPlacementMatch_whenPreviewing_thenTheNewAndTheFormerNameLeadToItsRaces(String matchday, String tab) throws Exception {
        // given
        var bracket = playoffs.createBracket(season.getId(), new org.ctc.domain.service.PlayoffService.BracketSetup(org.ctc.domain.model.PhaseType.PLACEMENT,
                "Test Placement", 4, 9, org.ctc.domain.model.PlacementMatches.ALL, 2, null, null, null, null, null, null, false));
        var matchup = bracket.getRounds().getFirst().getMatchups().getLast();
        matchup.setTeam1(first.getHomeTeam());
        matchup.setTeam2(first.getAwayTeam());
        playoffs.addRaceToMatchup(matchup.getId(), null, null, START.plusSeconds(86400));
        second = playoffs.addRaceToMatchup(matchup.getId(), null, null, START.plusSeconds(90000));
        room = "CTC – " + season.getYear() + " – " + matchday + " – T-LSA vs. T-LSB";
        workbook("one", tab);

        // when / then
        assertThat(only("one").raceId()).isEqualTo(second.getId());
    }

    @Test
    void givenRoomOfAnotherYearOrUnknownTeamsOrATrackWithTwoSpellings_whenPreviewing_thenNothingIsGuessed() throws Exception {
        // given
        season.getTracks().add(tracks.save(new Track("Test Ring B Reverse")));
        workbook("year", "Sheet1", "Room Name|CTC - 1999 - MD1 - T-LSA vs. T-LSB");
        workbook("teams", "Sheet1", "Room Name|CTC - " + season.getYear() + " - MD1 - T-LSA vs. T-XYZ");
        entities.flush();

        // when
        var preview = imports.preview(season.getId(), "year\nteams");

        // then
        assertThat(preview.entries()).hasSize(2).allSatisfy(entry -> {
            assertThat(entry.raceId()).isNull();
            assertThat(entry.open()).contains("Track: \"Test Ring Layout B Reverse\" is not exactly one track of this season");
        });
        assertThat(preview.races()).extracting(LobbySettingsImportService.RaceChoice::label).containsExactly("MD 1 · T-LSA vs T-LSB");
    }

    @Test
    void givenChangedSheetForeignRaceOrRepeatedRace_whenSaving_thenRejectWithoutChanges() throws Exception {
        // given
        workbook("one", "Test Lobby NSX GT500 '08");
        var entry = only("one");
        var other = helper.createFullSeasonFixture("T-LSO").race();
        workbook("one", "Test Lobby NSX GT500 '08", "Tyre Wear Rate|9x");
        entities.flush();

        // when / then
        assertThat(imports.save(season.getId(), List.of(select(entry, first.getId())))).singleElement()
                .satisfies(outcome -> assertThat(outcome.message()).contains("changed since the preview"));
        var current = only("one");
        assertThat(imports.save(season.getId(), List.of(select(current, other.getId())))).singleElement()
                .satisfies(outcome -> assertThat(outcome.message()).contains("another season"));
        assertThatThrownBy(() -> imports.save(season.getId(), List.of(select(current, first.getId()), select(current, first.getId()))))
                .isInstanceOf(BusinessRuleException.class);
        assertThatThrownBy(() -> imports.save(season.getId(), List.of(select(current, null)))).isInstanceOf(BusinessRuleException.class);
        assertThat(stored(first).getSettings()).isNull();
    }

    @Test
    void givenOneUnreadableLink_whenImportingThroughThePages_thenTheOtherSheetIsSaved() throws Exception {
        // given
        workbook("one", "Test Lobby NSX GT500 '08");
        when(sheets.getSheetNames("locked")).thenThrow(mock(PermissionGoogleApiException.class));
        entities.flush();
        mvc.perform(get("/admin/import/lobby-settings")).andExpect(status().isOk());

        // when
        var page = org.jsoup.Jsoup.parse(mvc.perform(post("/admin/import/lobby-settings/preview").param("seasonId", season.getId().toString())
                .param("links", "locked\none")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        // then
        assertThat(page.select("[data-testid=lobby-problems]").text()).contains("locked").contains("share the sheet");
        assertThat(page.select("[data-testid=lobby-entry]")).hasSize(1);
        assertThat(page.select("option[selected]").val()).isEqualTo(first.getId().toString());

        // when
        var save = post("/admin/import/lobby-settings/save");
        page.select("form[action$=/save] input[type=hidden]").forEach(input -> save.param(input.attr("name"), input.val()));
        var saved = mvc.perform(save.param("rows[0].raceId", first.getId().toString()))
                .andExpect(redirectedUrl("/admin/import/lobby-settings?seasonId=" + season.getId())).andReturn();

        // then
        var result = org.jsoup.Jsoup.parse(mvc.perform(get("/admin/import/lobby-settings").flashAttrs(saved.getFlashMap()))
                .andReturn().getResponse().getContentAsString());
        assertThat(result.select("[data-testid=lobby-outcomes]").text()).contains("Saved").contains("MD 1 · T-LSA vs T-LSB");
        assertThat(stored(first).getSettings().getTyreWearMultiplier()).isEqualTo(4);

        // when
        var rejected = mvc.perform(post("/admin/import/lobby-settings/save").param("seasonId", season.getId().toString()).param("links", "one")).andReturn();

        // then
        assertThat(mvc.perform(get("/admin/import/lobby-settings").flashAttrs(rejected.getFlashMap())).andReturn().getResponse().getContentAsString())
                .as("the links stay after a rejected save").contains(">one</textarea>");
    }

    @Test
    void givenRacesWithoutDifferentStarts_whenPreviewing_thenTheOrderIsLeftToTheAdmin() throws Exception {
        // given
        first.setDateTime(null);
        second = race(first.getMatch(), null);
        when(sheets.getSheetNames("two")).thenReturn(List.of("Race 1"));
        when(sheets.readColumns(eq("two"), any(), any())).thenReturn(List.of(LobbySheetTest.rows(room)));

        // when
        var entry = only("two");

        // then
        assertThat(entry.raceId()).isNull();
        assertThat(entry.reason()).contains("no different start times");
    }

    @Test
    void givenReversedSecondRace_whenSaving_thenItKeepsItsTeams() throws Exception {
        // given
        second = race(first.getMatch(), START.plusSeconds(3600));
        second.setHomeTeamOverride(first.getMatch().getAwayTeam());
        second.setAwayTeamOverride(first.getMatch().getHomeTeam());
        workbook("two", "Race 2");

        // when
        var entry = only("two");
        var outcome = imports.save(season.getId(), List.of(select(entry, entry.raceId()))).getFirst();

        // then
        assertThat(entry.raceId()).isEqualTo(second.getId());
        assertThat(outcome.saved()).as(outcome.message()).isTrue();
        assertThat(stored(second).getHomeTeam().getShortName()).isEqualTo("T-LSB");
        assertThat(stored(second).getAwayTeam().getShortName()).isEqualTo("T-LSA");
    }

    @Test
    void givenDryTyresAndNoRequirement_whenSaving_thenTheRaceFormRulesApply() throws Exception {
        // given
        workbook("one", "Sheet1", "Usable Tyre & Types|Soft, Medium", "Required Tyre Type|--");

        // when
        var entry = only("one");
        imports.save(season.getId(), List.of(select(entry, first.getId())));

        // then
        assertThat(entry.fields()).contains(new Field("Available tyres", "RS, RM, I, W"), new Field("Mandatory tyres", "None"));
        assertThat(stored(first).getSettings().getAvailableTyres()).isEqualTo("RS, RM, I, W");
        assertThat(stored(first).getSettings().getMandatoryTyres()).isEqualTo("None");
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {"Required Tyre Type Change|Soft, Medium; RS, RM", "Required Tyre Type|Hard; RH", "Required Tyre Type Change|None; None"})
    void givenMandatoryTyresInTheSheet_whenSaving_thenTheRaceGetsExactlyThem(String row, String expected) throws Exception {
        // given
        workbook("one", "Sheet1", row);

        // when
        var entry = only("one");
        imports.save(season.getId(), List.of(select(entry, first.getId())));

        // then
        assertThat(entry.fields()).contains(new Field("Mandatory tyres", expected));
        assertThat(stored(first).getSettings().getMandatoryTyres()).isEqualTo(expected);
    }

    @Test
    void givenUnreadableMandatoryTyres_whenSaving_thenTheRaceIsNotSavedInsteadOfStoringNone() throws Exception {
        // given
        workbook("one", "Sheet1", "Required Tyre Type Change|Softs or so");

        // when
        var entry = only("one");
        var outcome = imports.save(season.getId(), List.of(select(entry, first.getId()))).getFirst();

        // then
        assertThat(entry.fields()).contains(new Field("Mandatory tyres", "Softs or so"));
        assertThat(outcome.saved()).isFalse();
        assertThat(outcome.message()).contains("known tyre compounds");
    }

    @Test
    void givenUnknownTyreCategoryPoolAndRaceWithResults_whenPreviewing_thenSayWhatStaysOpenAndMarkTheRace() throws Exception {
        // given
        season.setCarPoolMode(CarPoolMode.CATEGORY_POOL);
        first.getResults().add(new RaceResult(first, helper.createDriver("T-LS-Driver", "Driver"), 1, 1, false));
        workbook("one", "Test Lobby NSX GT500 '08", "Usable Tyre & Types|Soft, Banana", "Start Type|Flying");
        entities.flush();

        // when
        var preview = imports.preview(season.getId(), "one");

        // then
        assertThat(preview.races().getFirst().label()).endsWith("(results)");
        assertThat(preview.entries().getFirst().open()).contains("Car: this season has a category pool, choose the entry in the race",
                "Start type");
    }

    @Test
    void givenRoomThatNamesOneTeamTwice_whenPreviewing_thenTheTabIsListedWithoutARace() throws Exception {
        // given
        workbook("one", "Sheet1", "Room Name|CTC - " + season.getYear() + " - MD1 - T-LSA vs. T-LSA");

        // when / then
        assertThat(only("one").raceId()).isNull();
    }
}
