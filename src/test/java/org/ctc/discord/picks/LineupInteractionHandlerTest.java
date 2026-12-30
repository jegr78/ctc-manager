package org.ctc.discord.picks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.RetryLaterException;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.dataimport.DriverNameComparison;
import org.ctc.domain.lineups.LineupChoice;
import org.ctc.domain.lineups.LineupReceipt;
import org.ctc.domain.lineups.LineupTarget;
import org.ctc.domain.lineups.LineupView;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.model.LineupStatus;
import org.ctc.domain.model.Team;
import org.ctc.domain.picks.AuthorizedPickActor;
import org.ctc.domain.picks.ChannelPickActor;
import org.ctc.domain.service.LineupSubmissionService;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.PsnAliasRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.DriverSearchService;
import org.ctc.domain.service.LineupTargetService;
import org.ctc.domain.service.PickAccessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class LineupInteractionHandlerTest {
    final Clock clock = Clock.fixed(Instant.parse("2035-01-01T12:00:00Z"), ZoneOffset.UTC);
    final AtomicLong epoch = new AtomicLong();
    final PickAccessService access = mock(PickAccessService.class);
    final LineupTargetService targets = mock(LineupTargetService.class);
    final LineupSubmissionService submissions = mock(LineupSubmissionService.class);
    final DriverSearchService search = mock(DriverSearchService.class);
    final LineupInteractionHandler handler = new LineupInteractionHandler(access, targets, submissions, search, new LineupSessionStore(clock, epoch::get, 8));
    final UUID race = UUID.randomUUID(), team = UUID.randomUUID(), nextRace = UUID.randomUUID();
    final ChannelPickActor channel = new ChannelPickActor("100", "200", "300", Set.of(new ChannelPickActor.Binding(UUID.randomUUID(), team)));
    final AuthorizedPickActor actor = new AuthorizedPickActor(race, UUID.randomUUID(), team, "300",
            new AuthorizedPickActor.ChannelContext("100", "200", 0, team));
    final List<LineupChoice> roster = IntStream.range(0, 30).mapToObj(i -> new LineupChoice(UUID.randomUUID(), "Test_D" + i, null, "Test_D" + i + " · ORG1")).toList();
    final LineupTarget target = new LineupTarget(race, team, "MD1 | ORG1 vs OPP (home) | Race 1/2 | 2035-01-10 20:00 Berlin", LineupStatus.MISSING, 0,
            true, "Open until the deadline", Instant.parse("2035-01-10T18:00:00Z"), Instant.parse("2035-01-10T19:00:00Z"));
    PickInteractionHandlerTest.Response response;
    String eventChannel = "200";

    @BeforeEach
    void setUp() {
        // given
        when(access.authorizeChannel("100", "200", "300")).thenReturn(channel);
        when(access.authorizeLineupTarget(eq(channel), any(), eq(team))).thenReturn(actor);
        when(targets.list(channel)).thenReturn(List.of(target));
        when(targets.load(channel, race, team)).thenReturn(new LineupView(target, 6, null, false, roster));
        when(submissions.submit(eq(race), eq(team), anyLong(), any(), eq(actor), any(), anyBoolean())).thenAnswer(call ->
                new LineupReceipt(race, team, call.getArgument(3), 1, 1, clock.instant(), "300", List.of()));
        when(targets.nextLeg(channel, race, team)).thenReturn(Optional.empty());
        when(search.search(anyString())).thenReturn(new DriverSearchService.Result(null, List.of()));
    }

    @Test
    void givenThirtyDrivers_whenSelectingAcrossPagesAndAddingNewDriver_thenSubmitOrderedLineupOnlyAfterConfirming() {
        // given
        command(); chooseTarget(); click("Enter lineup");
        assertThat(response.last().selection().options()).as("the first page holds 25 drivers").hasSize(25);
        assertThat(response.last().selection().maxValues()).isEqualTo(25);
        assertThat(response.last().selection().minValues()).as("a page can be cleared").isZero();
        // when
        selectDrivers(roster.subList(0, 4));
        click("Next drivers");
        selectDrivers(roster.subList(26, 27));
        click("New driver");
        submitModal(Map.of("psn", List.of("Test_New1"), "name", List.of("Newcomer")));
        assertThat(response.last().content()).contains("Selected 6/6", "Newcomer (Test\\_New1) (new driver)");
        verifyNoInteractions(submissions);
        click("Review lineup");
        click("Confirm lineup");
        // then
        var payload = ArgumentCaptor.forClass(LineupPayload.class);
        verify(submissions).submit(eq(race), eq(team), eq(0L), any(), eq(actor), payload.capture(), eq(false));
        assertThat(payload.getValue().driverIds()).containsExactly(roster.get(0).driverId(), roster.get(1).driverId(),
                roster.get(2).driverId(), roster.get(3).driverId(), roster.get(26).driverId());
        assertThat(payload.getValue().proposed()).extracting(LineupPayload.Entry::psnId).containsExactly("Test_New1");
        assertThat(response.allText()).contains("Saved revision 1", "Use /lineup to see or change your lineup.");
    }

    @Test
    void givenMemberWithoutTeamRole_whenOpeningLineups_thenExplainTheRoleRequirement() {
        // given
        when(access.authorizeChannel("100", "200", "300")).thenThrow(new org.ctc.domain.picks.TeamRoleRequiredException());
        // when
        command();
        // then
        assertThat(response.allText()).contains("Picks and lineups need your team's Discord role.");
        verifyNoInteractions(targets);
    }

    @Test
    void givenTooManyDrivers_whenSelecting_thenKeepPreviousSelectionAndExplain() {
        // given
        command(); chooseTarget(); click("Enter lineup");
        selectDrivers(roster.subList(0, 6));
        click("Next drivers");
        // when
        selectDrivers(roster.subList(25, 26));
        // then
        assertThat(response.last().content()).contains("A lineup has at most 6 drivers", "Selected 6/6");
    }

    @Test
    void givenShortLineup_whenReviewing_thenRequireExplicitShortfallConfirmation() {
        // given
        command(); chooseTarget(); click("Enter lineup");
        selectDrivers(roster.subList(0, 4));
        // when
        click("Review lineup");
        // then
        assertThat(response.last().buttons()).extracting(PickGatewayMessage.Button::label).doesNotContain("Confirm lineup")
                .contains("Confirm with 4 of 6 drivers");
        click("Confirm with 4 of 6 drivers");
        verify(submissions).submit(eq(race), eq(team), eq(0L), any(), eq(actor), any(), eq(true));
    }

    @Test
    void givenRejectedOverlap_whenConfirming_thenShowTheReasonAndKeepTheDraft() {
        // given
        when(submissions.submit(any(), any(), anyLong(), any(), any(), any(), anyBoolean()))
                .thenThrow(new BusinessRuleException("A driver may field for only one team of an organisation on a matchday: Test_D1 is already in the lineup of ORG2"));
        command(); chooseTarget(); click("Enter lineup");
        selectDrivers(roster.subList(0, 6));
        click("Review lineup");
        // when
        click("Confirm lineup");
        // then
        assertThat(response.last().content()).contains("Not saved: A driver may field for only one team", "ORG2");
        assertThat(response.last().buttons()).extracting(PickGatewayMessage.Button::label).contains("Confirm lineup");
    }

    @Test
    void givenNextLegOpen_whenUsingLineupForNextLeg_thenPrefillReviewForThatLeg() {
        // given
        var next = new LineupTarget(nextRace, team, "MD1 | ORG1 vs OPP (away) | Race 2/2 | 2035-01-10 21:00 Berlin", LineupStatus.MISSING, 0,
                true, "Open until the deadline", null, null);
        when(targets.nextLeg(channel, race, team)).thenReturn(Optional.of(next));
        when(targets.load(channel, nextRace, team)).thenReturn(new LineupView(next, 6, null, false, roster));
        command(); chooseTarget(); click("Enter lineup");
        selectDrivers(roster.subList(0, 6));
        click("Review lineup"); click("Confirm lineup");
        // when
        click("Use this lineup for the next race");
        // then
        assertThat(response.last().content()).contains("Race 2/2", "Prefilled with the lineup of the previous race", "Test\\_D5");
        assertThat(response.last().buttons()).extracting(PickGatewayMessage.Button::label).contains("Confirm lineup");
    }

    @Test
    void givenDiscordDoesNotAnswerAfterSaving_whenConfirming_thenReportTheSavedRevisionWithoutTheNextLegButton() {
        // given
        when(targets.nextLeg(channel, race, team)).thenThrow(new RetryLaterException("Discord did not answer. Nothing was changed."));
        command(); chooseTarget(); click("Enter lineup");
        selectDrivers(roster.subList(0, 6));
        click("Review lineup");
        // when
        click("Confirm lineup");
        // then
        assertThat(response.notices).as("nothing may deny the saved lineup").isEmpty();
        assertThat(response.last().content()).contains("Saved revision 1");
        assertThat(response.last().buttons()).extracting(PickGatewayMessage.Button::label).containsExactly("Choose another race");
    }

    @Test
    void givenRestoredGeneration_whenUsingOldDialog_thenExpire() {
        // given
        command();
        String select = response.last().selection().id();
        epoch.incrementAndGet();
        // when
        dispatch(PickGatewayInteraction.Kind.SELECT, select, Map.of("selection", List.of(race + ":" + team)));
        // then
        assertThat(response.allText()).as("a restore invalidates the dialog").contains("Use /lineup to reload");
        verify(targets, never()).load(any(), any(), any());
    }

    @Test
    void givenClosedNewDriverForm_whenUsingTheSameMessageAgain_thenReopenItAndKeepTheDriverMenu() {
        // given
        command(); chooseTarget(); click("Enter lineup");
        var message = response.last();
        String newDriver = message.buttons().stream().filter(b -> b.label().equals("New driver")).findFirst().orElseThrow().id();
        // when
        for (int attempt = 0; attempt < 20; attempt++) {
            dispatch(PickGatewayInteraction.Kind.BUTTON, newDriver, Map.of());
            assertThat(response.modal).as("opening %d after a closed form", attempt + 1).isNotNull();
        }
        dispatch(PickGatewayInteraction.Kind.SELECT, message.selection().id(),
                Map.of("selection", List.of(roster.getFirst().driverId().toString())));
        // then
        assertThat(response.last().content()).as("the driver menu of the same message still works").contains("Selected 1/6");
    }

    @Test
    void givenDiscordDoesNotAnswer_whenReviewing_thenKeepTheMessageAndAcceptTheSameButtonLater() {
        // given
        command(); chooseTarget(); click("Enter lineup"); selectDrivers(roster.subList(0, 6));
        String review = response.last().buttons().stream().filter(b -> b.label().equals("Review lineup")).findFirst().orElseThrow().id();
        when(access.authorizeChannel("100", "200", "300")).thenThrow(new RetryLaterException("Discord did not answer")).thenReturn(channel);
        // when
        dispatch(PickGatewayInteraction.Kind.BUTTON, review, Map.of());
        // then
        assertThat(response.notices).containsExactly("Discord did not answer");
        assertThat(response.text).as("a text reply would remove the controls").isEmpty();
        dispatch(PickGatewayInteraction.Kind.BUTTON, review, Map.of());
        assertThat(response.last().buttons()).extracting(PickGatewayMessage.Button::label).contains("Confirm lineup");
    }

    @Test
    void givenThreeDialogs_whenOpeningAFourthChannel_thenReplaceOnlyTheOldest() {
        // given
        when(access.authorizeChannel(eq("100"), anyString(), eq("300"))).thenReturn(channel);
        var menus = new ArrayList<String>();
        // when
        for (String opened : List.of("201", "202", "203", "204")) { eventChannel = opened; command(); menus.add(response.last().selection().id()); }
        // then
        var leg = Map.of("selection", List.of(race + ":" + team));
        eventChannel = "201"; dispatch(PickGatewayInteraction.Kind.SELECT, menus.get(0), leg);
        assertThat(response.messages).as("the oldest dialog gave way").isEmpty();
        for (int kept = 1; kept < 4; kept++) {
            eventChannel = "20" + (kept + 1); dispatch(PickGatewayInteraction.Kind.SELECT, menus.get(kept), leg);
            assertThat(response.messages).as("dialog %d stays usable", kept + 1).hasSize(1);
        }
    }

    @Test
    void givenAnExactMatch_whenAddingANewDriver_thenSelectTheExistingDriver() {
        // given
        var hit = hit("RA_Nick88");
        when(search.search("ra_nick")).thenReturn(new DriverSearchService.Result(hit, List.of()));
        openDrivers();
        // when
        type("ra_nick");
        // then
        assertThat(response.last().content()).contains("RA\\_Nick88 is already registered and was selected.", "1. RA\\_Nick88", "Selected 1/6")
                .doesNotContain("new driver)");
        assertThat(selectedOptions()).as("a wrong pick can be removed in the list").containsExactly(hit.driverId().toString());
        type("ra_nick");
        assertThat(response.last().content()).as("a second time").contains("RA\\_Nick88 is already in the lineup.", "Selected 1/6");
        assertThat(submitted().driverIds()).containsExactly(hit.driverId());
    }

    @Test
    void givenSimilarDrivers_whenAddingANewDriver_thenOfferThemBeforeTheNewDriver() {
        // given
        var first = hit("RA_Nick88"); var second = hit("Nick_881");
        when(search.search("nick88")).thenReturn(new DriverSearchService.Result(null, List.of(first, second)));
        openDrivers();
        // when
        type("nick88");
        // then
        assertThat(response.last().content()).contains("nick88").contains("Nothing has been added yet.");
        assertThat(response.last().selection().placeholder()).isEqualTo("Choose a driver");
        assertThat(response.last().selection().options()).extracting(PickGatewayModal.Option::label)
                .containsExactly("RA_Nick88 · last team MRL (2026)", "Nick_881 · last team MRL (2026)");
        assertThat(labels()).containsExactly("Add nick88 as a new driver", "Back to the drivers");
        // when
        dispatch(PickGatewayInteraction.Kind.SELECT, response.last().selection().id(), Map.of("selection", List.of(second.driverId().toString())));
        // then
        assertThat(response.last().content()).contains("Nick\\_881 is already registered and was selected.", "Selected 1/6");
        assertThat(submitted().driverIds()).containsExactly(second.driverId());
    }

    @Test
    void givenSimilarDrivers_whenAddingTheTypedNameOrGoingBack_thenOnlyTheFirstCreatesAProposal() {
        // given
        when(search.search("nick88")).thenReturn(new DriverSearchService.Result(null, List.of(hit("RA_Nick88"))));
        openDrivers();
        // when / then
        type("nick88");
        click("Back to the drivers");
        assertThat(response.last().content()).contains("Selected 0/6");
        submitNew("nick88", "Nick");
        click("Add nick88 as a new driver");
        assertThat(response.last().content()).contains("New driver added.", "Nick (nick88) (new driver)", "Selected 1/6");
        assertThat(submitted().proposed()).containsExactly(LineupPayload.Entry.proposal("nick88", "Nick"));
    }

    @Test
    void givenTextThatIsNoPsnId_whenAddingANewDriver_thenItOnlySearches() {
        // given
        when(search.search("88 nick")).thenReturn(new DriverSearchService.Result(null, List.of(hit("RA_Nick88"))));
        openDrivers();
        // when / then
        type("88 nick");
        assertThat(labels()).containsExactly("Back to the drivers");
        click("Back to the drivers");
        type("99 nobody");
        assertThat(response.last().content()).contains("A new driver's PSN ID has 3 to 16 letters", "Selected 0/6");
    }

    @Test
    void givenADriverWhoRacedForAnotherTeam_whenChoosingHim_thenExplainAndDoNotSelectHim() {
        // given
        var hit = hit("RA_Nick88");
        when(search.search("RA_Nick88")).thenReturn(new DriverSearchService.Result(hit, List.of()));
        when(targets.refusal(race, team, hit.driverId())).thenReturn(Optional.of("RA_Nick88 already raced for MRL this season and cannot race for another team"));
        openDrivers();
        // when
        type("RA_Nick88");
        // then
        assertThat(response.last().content()).contains("RA\\_Nick88 already raced for MRL this season and cannot race for another team.", "Selected 0/6");
    }

    @Test
    void givenAFullLineup_whenChoosingAMatch_thenKeepTheSelectionAndExplain() {
        // given
        when(search.search("nick88")).thenReturn(new DriverSearchService.Result(null, List.of(hit("RA_Nick88"))));
        openDrivers();
        selectDrivers(roster.subList(0, 6));
        // when
        type("nick88");
        // then
        assertThat(response.last().content()).contains("A lineup has at most 6 drivers. Remove a driver first.", "Selected 6/6");
    }

    @Test
    void givenSearchedAndNewDrivers_whenUsingTheLineupForTheNextRace_thenCarryBoth() {
        // given
        var hit = hit("RA_Nick88");
        when(search.search("RA_Nick88")).thenReturn(new DriverSearchService.Result(hit, List.of()));
        when(targets.nextLeg(channel, race, team)).thenReturn(Optional.of(target));
        openDrivers();
        type("RA_Nick88");
        type("Test_New1");
        click("Review lineup"); click("Confirm with 2 of 6 drivers");
        // when
        click("Use this lineup for the next race");
        // then
        assertThat(response.last().content()).contains("1. RA\\_Nick88", "2. Test\\_New1 (new driver)");
    }

    @Test
    void givenAMistypedNewDriver_whenRemovingAndEnteringHimAgain_thenTheNewSpellingAndNameCount() {
        // given
        openDrivers();
        type("test_new1");
        click("Remove new drivers");
        // when
        submitNew("Test_New1", "Newcomer");
        // then
        assertThat(submitted().proposed()).containsExactly(LineupPayload.Entry.proposal("Test_New1", "Newcomer"));
    }

    @Test
    void givenAsManyMatchesAsTheListHolds_whenSearching_thenAskForALongerName() {
        // given
        when(search.search("ngr")).thenReturn(new DriverSearchService.Result(null, IntStream.range(0, 25).mapToObj(i -> hit("NGR_" + i)).toList()));
        openDrivers();
        // when
        type("ngr");
        // then
        assertThat(response.last().content()).contains("Type more of the name to narrow the list.");
    }

    @Test
    void givenBothKinds_whenRemovingNewDrivers_thenTheExistingOnesStay() {
        // given
        openDrivers();
        selectDrivers(roster.subList(0, 1));
        type("Test_New1");
        // when
        click("Remove new drivers");
        // then
        assertThat(response.last().content()).contains("New drivers removed.", "Selected 1/6", "Test\\_D0").doesNotContain("Test\\_New1");
    }

    @Test
    void givenARememberedProposal_whenReplacingTheLineup_thenItCountsOnceAndCanBeDeselected() {
        // given
        var proposal = LineupPayload.Entry.proposal("Test_New1", "Newcomer");
        var choices = new ArrayList<>(roster.subList(0, 3));
        choices.add(LineupChoice.of(proposal, "new driver"));
        when(targets.load(channel, race, team)).thenReturn(new LineupView(target,
                6, new LineupPayload(6, List.of(new LineupPayload.Entry(roster.getFirst().driverId(), "Test_D0", null), proposal)), false, choices));
        // when
        command(); chooseTarget(); click("Replace lineup");
        // then
        assertThat(response.last().content()).contains("Selected 2/6");
        type("test_new1");
        assertThat(response.last().content()).contains("Test\\_New1 is already in the lineup.", "Selected 2/6");
        selectDrivers(roster.subList(0, 1));
        assertThat(response.last().content()).contains("Selected 1/6");
        type("TEST_New1");
        assertThat(submitted().proposed()).as("the new spelling counts, the name stays").containsExactly(LineupPayload.Entry.proposal("TEST_New1", "Newcomer"));
    }

    @Test
    void givenTheVideoGuide_whenRepeatingItsSteps_thenEveryExpectedTextAppears() {
        // given
        var drivers = java.util.stream.Stream.of("Ashby", "Hawke", "Kolb", "Lindqvist", "Marlow", "Reyes", "Tamsin", "Vance")
                .map(name -> { var driver = new Driver("NGR_" + name, name); driver.setId(UUID.randomUUID()); return driver; }).toList();
        var repository = mock(DriverRepository.class);
        when(repository.findAllWithAliases()).thenReturn(drivers);
        var matching = new DriverMatchingService(repository, mock(PsnAliasRepository.class));
        var teams = mock(TeamRepository.class);
        when(teams.findAll()).thenReturn(List.of(new Team("Northgate Racing", "NGR")));
        var real = new DriverSearchService(repository, teams, mock(RaceResultRepository.class),
                matching, new DriverNameComparison(matching));
        when(search.search(anyString())).thenAnswer(call -> real.search(call.getArgument(0)));
        var choices = new ArrayList<>(drivers.stream().map(driver -> LineupChoice.known(driver, "NGR")).toList());
        var saved = new java.util.concurrent.atomic.AtomicReference<LineupPayload>();
        when(targets.load(channel, race, team)).thenAnswer(call -> new LineupView(target, 6, saved.get(), false, choices));
        when(submissions.submit(any(), any(), anyLong(), any(), any(), any(), anyBoolean())).thenAnswer(call -> {
            saved.set(call.getArgument(5));
            if (choices.size() == 8) choices.add(LineupChoice.of(saved.get().proposed().getFirst(), "new driver"));
            return new LineupReceipt(race, team, call.getArgument(3), 1, 1, clock.instant(), "300", List.of());
        });
        // when / then
        command(); expect("Lineups");
        chooseTarget(); expect("No confirmed lineup");
        click("Enter lineup"); expect("Selected 0/6");
        toggle("NGR_Marlow", "NGR_Hawke", "NGR_Lindqvist", "NGR_Tamsin", "NGR_Reyes"); expect("Selected 5/6");
        type("NGR_Falk"); expect("Selected 6/6");
        click("Review lineup"); expect("Nothing has been saved");
        click("Confirm lineup"); expect("Saved revision 1");
        command(); chooseTarget(); expect("Current lineup");
        click("Replace lineup"); expect("Selected 6/6");
        toggle("NGR_Reyes", "NGR_Kolb"); expect("NGR_Kolb"); expect("Selected 6/6");
        click("Review lineup"); expect("Nothing has been saved");
        click("Confirm lineup");
        command(); chooseTarget(); click("Replace lineup"); expect("Selected 6/6");
        toggle("NGR_Kolb"); expect("Selected 5/6");
        click("Review lineup");
        assertThat(labels()).contains("Confirm with 5 of 6 drivers");
    }

    private void expect(String text) { assertThat(response.last().content().replace("\\", "")).contains(text); }

    private void toggle(String... psnIds) {
        var options = response.last().selection().options();
        var values = new ArrayList<>(options.stream().filter(option -> option.defaultSelected() != List.of(psnIds).stream()
                .anyMatch(name -> option.label().contains(name))).map(PickGatewayModal.Option::value).toList());
        dispatch(PickGatewayInteraction.Kind.SELECT, response.last().selection().id(), Map.of("selection", values));
    }

    private void openDrivers() { command(); chooseTarget(); click("Enter lineup"); }
    private void type(String psnId) { submitNew(psnId, ""); }
    private void submitNew(String psnId, String name) { click("New driver"); submitModal(Map.of("psn", List.of(psnId), "name", List.of(name))); }
    private List<String> labels() { return response.last().buttons().stream().map(PickGatewayMessage.Button::label).toList(); }

    private List<String> selectedOptions() {
        var next = response.last().buttons().stream().anyMatch(button -> button.label().equals("Next drivers"));
        var selected = new ArrayList<>(response.last().selection().options().stream().filter(PickGatewayModal.Option::defaultSelected).map(PickGatewayModal.Option::value).toList());
        if (next) { click("Next drivers"); selected.addAll(selectedOptions()); click("Previous drivers"); }
        return selected;
    }

    private LineupPayload submitted() {
        click("Review lineup");
        click(labels().getFirst());
        var payload = ArgumentCaptor.forClass(LineupPayload.class);
        verify(submissions).submit(eq(race), eq(team), anyLong(), any(), eq(actor), payload.capture(), anyBoolean());
        return payload.getValue();
    }

    private static DriverSearchService.Hit hit(String psnId) {
        return new DriverSearchService.Hit(UUID.randomUUID(), psnId, psnId, psnId + " · last team MRL (2026)");
    }

    void command() { dispatch(PickGatewayInteraction.Kind.COMMAND, "lineup", Map.of()); }
    void chooseTarget() { dispatch(PickGatewayInteraction.Kind.SELECT, response.last().selection().id(), Map.of("selection", List.of(race + ":" + team))); }
    void click(String label) {
        dispatch(PickGatewayInteraction.Kind.BUTTON, response.last().buttons().stream().filter(b -> b.label().equals(label)).findFirst().orElseThrow().id(), Map.of());
    }
    void selectDrivers(List<LineupChoice> chosen) {
        dispatch(PickGatewayInteraction.Kind.SELECT, response.last().selection().id(),
                Map.of("selection", new ArrayList<>(chosen.stream().map(choice -> choice.driverId().toString()).toList())));
    }
    void submitModal(Map<String, List<String>> values) { dispatch(PickGatewayInteraction.Kind.MODAL, response.modal.id(), values); }
    void dispatch(PickGatewayInteraction.Kind kind, String action, Map<String, List<String>> values) {
        var previous = response;
        response = new PickInteractionHandlerTest.Response();
        if (previous != null && kind == PickGatewayInteraction.Kind.MODAL) response.modal = previous.modal;
        var event = new PickGatewayInteraction("1000", "100", eventChannel, "300", kind, action, values, clock.instant(), response);
        handler.onInteraction(event, new PickGatewayReply(response, clock, clock.instant(), epoch::get, Runnable::run));
    }
}
