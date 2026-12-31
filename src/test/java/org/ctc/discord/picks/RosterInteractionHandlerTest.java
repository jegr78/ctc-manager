package org.ctc.discord.picks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.ctc.domain.model.RosterRequestKind.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.ctc.discord.picks.PickGatewayInteraction.Kind;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.RetryLaterException;
import org.ctc.domain.lineups.LineupChoice;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.Team;
import org.ctc.domain.picks.PlannedRosterChange;
import org.ctc.domain.picks.RosterAccessException;
import org.ctc.domain.picks.RosterActor;
import org.ctc.domain.picks.RosterChange;
import org.ctc.domain.picks.RosterView;
import org.ctc.domain.picks.TeamRoleRequiredException;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.PsnAliasRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.dataimport.DriverNameComparison;
import org.ctc.domain.service.DriverSearchService;
import org.ctc.domain.service.PickAccessService;
import org.ctc.domain.service.RosterRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class RosterInteractionHandlerTest {
    private static final String EXPIRED = "This dialog expired or was reset. Use /roster to start again.";
    private static final String USED = "This button or menu was already used. Go on with the latest message.";
    private final PickDraftSessionStoreTest.MutableClock clock = new PickDraftSessionStoreTest.MutableClock();
    private final AtomicLong epoch = new AtomicLong();
    private final PickAccessService access = mock(PickAccessService.class);
    private final RosterRequestService requests = mock(RosterRequestService.class);
    private final DriverSearchService search = mock(DriverSearchService.class);
    private final RosterInteractionHandler handler = new RosterInteractionHandler(access, requests, search, new RosterSessionStore(clock, epoch::get, 8));
    private final RosterActor actor = new RosterActor("100", "200", "300", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0);
    private final LineupChoice nick = driver("RA_Nick88"), falk = driver("MRL_Falk"), kolb = driver("MRL_Kolb"), hawke = driver("MRL_Hawke"), sand = driver("ABC_Sand88");
    private PickInteractionHandlerTest.Response response;
    private Executor work = Runnable::run;
    private String user = "300";

    @BeforeEach
    void setUp() {
        when(access.authorizeRoster("100", "200", "300")).thenReturn(actor);
        show(List.of(falk, kolb, nick), List.of(hawke), List.of(), List.of());
        when(search.search(anyString())).thenReturn(new DriverSearchService.Result(null, List.of()));
        when(requests.plan(eq(actor), anyList())).thenAnswer(call -> {
            List<RosterChange> changes = call.getArgument(1);
            var change = changes.getLast();
            var known = Stream.of(nick, falk, kolb, hawke, sand).filter(driver -> driver.driverId().equals(change.driverId())).findFirst();
            return switch (change.kind()) {
                case ADD -> new PlannedRosterChange(change, known.map(LineupChoice::psnId).orElse(change.psnId()), "new driver");
                case REMOVE -> new PlannedRosterChange(change, known.orElseThrow().psnId(), known.orElseThrow().equals(kolb)
                        ? "has no results, leaves the roster" : "has results, is no longer active and stays bound to the team");
                case RENAME -> new PlannedRosterChange(change, known.orElseThrow().psnId(), "new PSN ID " + change.psnId());
                case BRING_BACK -> new PlannedRosterChange(change, known.orElseThrow().psnId(), "MRL_Hawke comes back into the roster");
            };
        });
    }

    @Test
    void givenRosterRequestsAndPlannedChanges_whenShown_thenTheOverviewNamesThemInOrder() {
        // given
        show(List.of(nick, falk, kolb), List.of(hawke),
                List.of(request(ADD, "TNR_Pike", null, null), request(RENAME, "MRL_Falk", "MRL_Falk99", null)),
                List.of(request(ADD, "ABC_Sand", null, "reason")));
        // when
        command();
        addNew("NGR_Vance");
        choose("Remove driver", kolb);
        // then
        assertThat(plain()).isEqualTo("""
                MRL · Season 2027
                Active: RA_Nick88, MRL_Falk, MRL_Kolb
                No longer active: MRL_Hawke
                Waiting for approval: add TNR_Pike, rename MRL_Falk to MRL_Falk99
                Rejected: add ABC_Sand (reason)

                Your changes, not sent yet:
                + add NGR_Vance (new driver)
                - remove MRL_Kolb: has no results, leaves the roster""");
        assertThat(rows()).containsExactly(List.of("Add driver", "Remove driver", "Change PSN ID", "Bring back driver", "Withdraw request"),
                List.of("Send 2 changes", "Discard"));
        verify(requests, never()).send(any(), any(), any());
    }

    @Test
    void givenNothingToRemoveOrWithdraw_whenOpened_thenOnlyUsefulButtonsAppear() {
        // given
        show(List.of(), List.of(), List.of(), List.of());
        // when
        command();
        // then
        assertThat(plain()).isEqualTo("MRL · Season 2027\nActive: nobody");
        assertThat(rows()).containsExactly(List.of("Add driver"));
    }

    @Test
    void givenADriverWithResults_whenRemoved_thenTheNoteSaysThatHeStaysBound() {
        // given
        command();
        // when
        choose("Remove driver", falk);
        // then
        assertThat(plain()).endsWith("- remove MRL_Falk: has results, is no longer active and stays bound to the team");
        assertThat(rows().getLast()).containsExactly("Send 1 change", "Discard");
    }

    @Test
    void givenAKnownPsnId_whenAdded_thenThatDriverIsPlanned() {
        // given
        when(search.search("old_nick")).thenReturn(new DriverSearchService.Result(hit(nick), List.of()));
        command();
        // when
        add("old_nick", "Ignored");
        // then
        assertThat(planned()).containsExactly(new RosterChange(ADD, nick.driverId(), null, null));
        assertThat(plain()).contains("+ add RA_Nick88 (");
    }

    @Test
    void givenSimilarNames_whenAdded_thenTheyAreOfferedBeforeANewDriver() {
        // given
        when(search.search("nick88")).thenReturn(new DriverSearchService.Result(null, List.of(hit(sand))));
        command();
        // when
        add("nick88", "Nick");
        // then
        verify(requests, never()).plan(any(), any());
        assertThat(plain()).isEqualTo("MRL · Season 2027\nThese drivers already exist and match nick88. "
                + "Choose the driver if he is one of them. Nothing has been added yet.");
        assertThat(response.last().selection().placeholder()).isEqualTo("Choose a driver");
        assertThat(options()).containsExactly("ABC_Sand88 · last team MRL (2026)");
        assertThat(rows()).containsExactly(List.of("Add nick88 as a new driver", "Back"));
        // when
        var offered = response.last();
        click("Add nick88 as a new driver");
        // then
        assertThat(planned()).containsExactly(new RosterChange(ADD, null, "nick88", "Nick"));
        // when
        dispatch(Kind.SELECT, offered.selection().id(), Map.of("selection", List.of(sand.driverId().toString())));
        assertThat(response.text).as("a choice of a message that was answered").containsExactly(USED);
        assertThat(response.messages).isEmpty();
    }

    @Test
    void givenSimilarNames_whenOneIsChosenOrTheManagerGoesBack_thenOnlyTheChoiceIsPlanned() {
        // given
        when(search.search("nick88")).thenReturn(new DriverSearchService.Result(null, List.of(hit(sand))));
        command();
        // when / then
        add("nick88", "");
        click("Back");
        assertThat(plain()).startsWith("MRL · Season 2027\nActive:").doesNotContain("Your changes");
        add("nick88", "");
        select(sand.driverId().toString());
        assertThat(planned()).containsExactly(new RosterChange(ADD, sand.driverId(), null, null));
    }

    @Test
    void givenTextThatIsNoPsnId_whenAdded_thenItOnlySearches() {
        // given
        when(search.search("88 nick")).thenReturn(new DriverSearchService.Result(null, List.of(hit(sand))));
        command();
        // when / then
        add("88 nick", "");
        assertThat(rows()).containsExactly(List.of("Back"));
        click("Back");
        add("99 nobody", "");
        assertThat(plain()).endsWith("\n\n**A new driver's PSN ID has 3 to 16 letters, digits, hyphens or underscores and starts with a letter.**");
        verify(requests, never()).plan(any(), any());
    }

    @Test
    void givenSimilarNamesOfTheOwnRoster_whenAdded_thenTheyAreNamedAndNotOffered() {
        // given
        when(search.search("nick88")).thenReturn(new DriverSearchService.Result(null, List.of(hit(nick), hit(sand), hit(falk), hit(hawke))));
        command();
        // when
        add("nick88", "");
        // then
        assertThat(plain()).isEqualTo("MRL · Season 2027\nAlready in your roster: RA_Nick88, MRL_Falk\nThese drivers already exist and match nick88. "
                + "Choose the driver if he is one of them. Nothing has been added yet.");
        assertThat(options()).as("a former driver can come back").containsExactly("ABC_Sand88 · last team MRL (2026)", "MRL_Hawke · last team MRL (2026)");
    }

    @Test
    void givenOnlySimilarNamesOfTheOwnRoster_whenAdded_thenThereIsNothingToChoose() {
        // given
        when(search.search("MRL_F")).thenReturn(new DriverSearchService.Result(null, List.of(hit(falk))));
        command();
        // when
        add("MRL_F", "");
        // then
        assertThat(plain()).isEqualTo("MRL · Season 2027\nAlready in your roster: MRL_Falk\nNothing has been added yet.");
        assertThat(response.last().selection()).isNull();
        assertThat(rows()).containsExactly(List.of("Add MRL_F as a new driver", "Back"));
    }

    @Test
    void givenARefusedChange_whenPlanned_thenTheReasonAppearsAndNothingIsAdded() {
        // given
        when(requests.plan(any(), any())).thenThrow(new BusinessRuleException("MRL_Kolb is in the submitted lineup of MRL for MD1. Correct it first"));
        command();
        // when
        choose("Remove driver", kolb);
        // then
        assertThat(plain()).endsWith("\n\n**MRL_Kolb is in the submitted lineup of MRL for MD1. Correct it first.**").doesNotContain("Your changes");
    }

    @Test
    void whenChangingAPsnId_thenActiveAndFormerDriversAreOfferedAndTheFormAsksForTheNewOne() {
        // given
        command();
        // when
        click("Change PSN ID");
        // then
        assertThat(response.last().selection().options()).extracting(PickGatewayModal.Option::label)
                .containsExactly("MRL_Falk · MRL", "MRL_Hawke · MRL", "MRL_Kolb · MRL", "RA_Nick88 · MRL");
        assertThat(response.last().selection().options()).extracting(PickGatewayModal.Option::description)
                .containsExactly(null, "No longer active", null, null);
        // when
        select(hawke.driverId().toString());
        // then
        assertThat(response.modal.title()).isEqualTo("Change PSN ID of MRL_Hawke");
        assertThat(response.modal.fields()).containsExactly(new PickGatewayModal.Text("psn", "New PSN ID", false, "", 3, 16, true));
        // when
        submit(Map.of("psn", List.of(" MRL_Hawke2 ")));
        // then
        assertThat(planned()).containsExactly(new RosterChange(RENAME, hawke.driverId(), "MRL_Hawke2", null));
        assertThat(plain()).endsWith("~ rename MRL_Hawke: new PSN ID MRL_Hawke2");
    }

    @Test
    void givenAPlannedChange_whenTheSameDriverIsChangedAgain_thenTheLatestOneIsSent() {
        // given
        command();
        rename(falk, "MRL_Falk1");
        click("Remove driver");
        select(kolb.driverId().toString());
        // when
        rename(falk, "MRL_Falk2");
        // then
        assertThat(plain()).contains("- remove MRL_Kolb", "~ rename MRL_Falk: new PSN ID MRL_Falk2")
                .doesNotContain("MRL_Falk1").endsWith("\n\nThis replaces your earlier change for MRL_Falk.");
        // when
        click("Remove driver");
        select(falk.driverId().toString());
        click("Send 2 changes");
        // then
        verify(requests).send(eq(actor), any(), eq(List.of(new RosterChange(REMOVE, kolb.driverId(), null, null),
                new RosterChange(REMOVE, falk.driverId(), null, null))));
    }

    @Test
    void givenAPlannedNewDriver_whenAddedAgain_thenTheLatestDisplayNameCounts() {
        // given
        command();
        add("New_Driver", "First");
        // when
        add("new_driver", "Second");
        // then
        assertThat(planned()).containsExactly(new RosterChange(ADD, null, "new_driver", "Second"));
        assertThat(plain()).endsWith("This replaces your earlier change for New_Driver.");
    }

    @Test
    void givenAPlannedChange_whenTheNextOneIsRefused_thenTheEarlierOneStays() {
        // given
        command();
        rename(falk, "MRL_Falk1");
        doThrow(new BusinessRuleException("MRL_Kolb is the PSN ID of another driver")).when(requests).plan(any(), any());
        // when
        rename(falk, "MRL_Kolb");
        // then
        assertThat(plain()).contains("~ rename MRL_Falk: new PSN ID MRL_Falk1").endsWith("\n\n**MRL_Kolb is the PSN ID of another driver.**");
    }

    @Test
    void whenBringingADriverBack_thenOnlyFormerOnesAreOffered() {
        // given
        command();
        // when
        click("Bring back driver");
        // then
        assertThat(options()).containsExactly("MRL_Hawke · MRL");
        select(hawke.driverId().toString());
        assertThat(planned()).containsExactly(new RosterChange(BRING_BACK, hawke.driverId(), null, null));
        assertThat(plain()).endsWith("+ bring back MRL_Hawke (MRL_Hawke comes back into the roster)");
    }

    @Test
    void whenOpeningTheAddForm_thenItAsksForPsnIdAndOptionalNameAsOftenAsNeeded() {
        // given
        command();
        String button = button("Add driver");
        // when / then
        for (int attempt = 0; attempt < 15; attempt++) {
            dispatch(Kind.BUTTON, button, Map.of());
            assertThat(response.modal.title()).as("opening %d after a closed form", attempt + 1).isEqualTo("Add driver");
        }
        assertThat(response.modal.fields()).containsExactly(new PickGatewayModal.Text("psn", "PSN ID", false, "", 3, 16, true),
                new PickGatewayModal.Text("name", "Display name (optional)", false, "", 0, 64, false));
    }

    @Test
    void givenPlannedChanges_whenSent_thenTheOverviewShowsThemAsWaiting() {
        // given
        command();
        addNew("NGR_Vance");
        choose("Remove driver", kolb);
        when(requests.send(any(), any(), any())).thenAnswer(call -> {
            show(List.of(falk, kolb, nick), List.of(hawke), List.of(request(ADD, "NGR_Vance", null, null), request(REMOVE, "MRL_Kolb", null, null)), List.of());
            return List.of(UUID.randomUUID(), UUID.randomUUID());
        });
        // when
        click("Send 2 changes");
        // then
        verify(requests).send(eq(actor), any(), eq(List.of(new RosterChange(ADD, null, "NGR_Vance", null), new RosterChange(REMOVE, kolb.driverId(), null, null))));
        assertThat(plain()).contains("Waiting for approval: add NGR_Vance, remove MRL_Kolb").doesNotContain("Your changes")
                .endsWith("\n\n2 changes sent. Management decides about them.");
        assertThat(rows()).hasSize(1);
    }

    @Test
    void givenARefusalAtSend_whenSentAgain_thenTheChangesStayUnderTheSameId() {
        // given
        when(requests.send(any(), any(), any())).thenThrow(new BusinessRuleException("There is already an open request for MRL_Kolb. Withdraw it first"))
                .thenThrow(new RetryLaterException("Discord did not answer")).thenThrow(new IllegalStateException("lost")).thenReturn(List.of());
        command();
        choose("Remove driver", kolb);
        // when / then
        click("Send 1 change");
        assertThat(plain()).contains("- remove MRL_Kolb").endsWith("\n\n**Not sent: There is already an open request for MRL_Kolb. Withdraw it first.**");
        String send = button("Send 1 change");
        dispatch(Kind.BUTTON, send, Map.of());
        assertThat(response.notices).containsExactly("Discord did not answer");
        dispatch(Kind.BUTTON, send, Map.of());
        assertThat(response.notices).as("an unknown outcome keeps the message").hasSize(1);
        dispatch(Kind.BUTTON, send, Map.of());
        assertThat(plain()).endsWith("1 change sent. Management decides about it.");
        assertThat(sentIds(4)).hasSize(1);
    }

    @Test
    void givenAFailureAfterSending_whenClickedAgain_thenTheSameBatchIsSentOnceMore() {
        // given
        command();
        choose("Remove driver", kolb);
        String send = button("Send 1 change");
        var view = requests.view(actor);
        when(requests.view(actor)).thenThrow(new IllegalStateException("lost")).thenReturn(view);
        // when
        dispatch(Kind.BUTTON, send, Map.of());
        // then
        assertThat(response.notices).hasSize(1);
        assertThat(response.messages).isEmpty();
        // when
        dispatch(Kind.BUTTON, send, Map.of());
        // then
        assertThat(plain()).endsWith("1 change sent. Management decides about it.").doesNotContain("Your changes");
        verify(requests, times(2)).send(eq(actor), any(), eq(List.of(new RosterChange(REMOVE, kolb.driverId(), null, null))));
        assertThat(sentIds(2)).hasSize(1);
    }

    @Test
    void givenTheRosterChangedWhileSaving_whenSentOrWithdrawn_thenTheOverviewSaysSo() {
        // given
        var open = request(ADD, "TNR_Pike", null, null);
        show(List.of(falk, kolb), List.of(), List.of(open), List.of());
        when(requests.send(any(), any(), any())).thenThrow(new BusinessRuleException("The roster changed while saving. Try again"));
        when(requests.withdraw(any(), any())).thenThrow(new BusinessRuleException("The roster changed while saving. Try again"));
        command();
        choose("Remove driver", kolb);
        // when / then
        click("Send 1 change");
        assertThat(plain()).endsWith("\n\n**Not sent: The roster changed while saving. Try again.**");
        click("Withdraw request");
        select(open.id().toString());
        assertThat(plain()).startsWith("MRL").endsWith("\n\n**Not withdrawn: The roster changed while saving. Try again.**");
    }

    @Test
    void givenAClickThatWaitsBehindAnother_whenTheButtonWasUsedMeanwhile_thenTheLatestMessageStays() {
        // given
        command();
        choose("Remove driver", kolb);
        String discard = button("Discard");
        work = late -> {
            work = Runnable::run;
            var waiting = response;
            dispatch(Kind.BUTTON, discard, Map.of());
            assertThat(plain()).endsWith("Your changes were discarded. Nothing was sent.");
            response = waiting;
            late.run();
        };
        // when
        dispatch(Kind.BUTTON, discard, Map.of());
        // then
        assertThat(response.notices).containsExactly(USED);
        assertThat(response.text).isEmpty();
        assertThat(response.messages).isEmpty();
    }

    @Test
    void givenADialogInUse_whenClickedAgain_thenItIsBusyAndTheMessageStays() {
        // given
        command();
        String remove = button("Remove driver");
        var second = new ArrayList<String>();
        when(requests.view(actor)).thenAnswer(call -> {
            var first = response;
            var other = new Thread(() -> dispatch(Kind.BUTTON, remove, Map.of()));
            other.start();
            other.join(10_000);
            second.addAll(response.text);
            assertThat(response.messages).isEmpty();
            response = first;
            return new RosterView("MRL", "Season 2027", List.of(kolb), List.of(), List.of(), List.of());
        });
        // when
        dispatch(Kind.BUTTON, remove, Map.of());
        // then
        assertThat(second).containsExactly("This dialog is busy. Try again shortly.");
        assertThat(options()).containsExactly("MRL_Kolb · MRL");
    }

    @Test
    void givenAChangedList_whenSentAgain_thenItHasAnotherId() {
        // given
        when(requests.send(any(), any(), any())).thenThrow(new BusinessRuleException("Refused"));
        command();
        choose("Remove driver", kolb);
        click("Send 1 change");
        // when
        choose("Remove driver", falk);
        click("Send 2 changes");
        // then
        assertThat(sentIds(2)).hasSize(2);
    }

    @Test
    void givenPlannedChanges_whenDiscarded_thenNothingIsLeftOrSent() {
        // given
        command();
        choose("Remove driver", kolb);
        // when
        click("Discard");
        // then
        assertThat(plain()).doesNotContain("remove MRL_Kolb").endsWith("\n\nYour changes were discarded. Nothing was sent.");
        assertThat(rows()).hasSize(1);
        verify(requests, never()).send(any(), any(), any());
    }

    @Test
    void givenTwentyChanges_whenShown_thenOnlySendingAndWithdrawingRemain() {
        // given
        show(List.of(falk, kolb, nick), List.of(hawke), List.of(request(ADD, "TNR_Pike", null, null)), List.of());
        command();
        // when
        IntStream.range(0, 20).forEach(index -> addNew("NGR_New" + index));
        // then
        assertThat(rows()).containsExactly(List.of("Withdraw request"), List.of("Send 20 changes", "Discard"));
        assertThat(plain()).endsWith("\n\nYou have 20 changes. Send or discard them before you add more.");
    }

    @Test
    void givenOpenRequests_whenSomeAreWithdrawn_thenOnlyTheChosenOnesAre() {
        // given
        var open = List.of(request(ADD, "TNR_Pike", null, null), request(RENAME, "MRL_Falk", "MRL_Falk99", null), request(REMOVE, "MRL_Kolb", null, null));
        show(List.of(falk, kolb), List.of(), open, List.of());
        when(requests.withdraw(any(), any())).thenReturn(1);
        command();
        // when
        click("Withdraw request");
        // then
        assertThat(response.last().selection().placeholder()).isEqualTo("Choose requests");
        assertThat(options()).containsExactly("add TNR_Pike", "rename MRL_Falk to MRL_Falk99", "remove MRL_Kolb");
        assertThat(response.last().selection().maxValues()).isEqualTo(3);
        // when
        select(open.get(0).id().toString(), open.get(1).id().toString());
        // then
        verify(requests).withdraw(actor, Set.of(open.get(0).id(), open.get(1).id()));
        assertThat(plain()).endsWith("\n\n1 request withdrawn. The others are no longer open.");
    }

    @Test
    void givenAForgedRequest_whenWithdrawn_thenTheDialogRefusesIt() {
        // given
        show(List.of(), List.of(), List.of(request(ADD, "TNR_Pike", null, null)), List.of());
        command();
        click("Withdraw request");
        // when
        select(UUID.randomUUID().toString());
        // then
        assertThat(response.text).containsExactly(EXPIRED);
        verify(requests, never()).withdraw(any(), any());
    }

    @Test
    void givenSixtyDrivers_whenRemovingOne_thenTheListPagesWithoutLosingAnyone() {
        // given
        var drivers = IntStream.range(0, 60).mapToObj(index -> driver("MRL_Driver" + (100 + index))).toList();
        show(drivers, List.of(), List.of(), List.of());
        when(requests.plan(any(), any())).thenReturn(new PlannedRosterChange(new RosterChange(REMOVE, drivers.get(59).driverId(), null, null), "MRL_Driver159", "note"));
        command();
        // when
        click("Remove driver");
        var seen = new ArrayList<>(options());
        assertThat(plain()).isEqualTo("MRL · Season 2027\nChoose the driver to remove from the roster. Page 1/3.");
        assertThat(rows()).containsExactly(List.of("Next", "Back"));
        click("Next");
        seen.addAll(options());
        assertThat(rows()).containsExactly(List.of("Previous", "Next", "Back"));
        click("Next");
        seen.addAll(options());
        // then
        assertThat(rows()).containsExactly(List.of("Previous", "Back"));
        assertThat(seen).containsExactlyElementsOf(drivers.stream().map(LineupChoice::label).toList());
        select(drivers.get(59).driverId().toString());
        assertThat(planned()).containsExactly(new RosterChange(REMOVE, drivers.get(59).driverId(), null, null));
    }

    @Test
    void givenAsMuchAsATeamCanHave_whenShown_thenEveryEntryFitsIntoTheMessages() {
        // given
        String reason = "_*".repeat(150);
        var drivers = IntStream.range(0, 60).mapToObj(index -> driver("A_________%06d".formatted(index))).toList();
        var open = IntStream.range(0, 50).mapToObj(index -> request(RENAME, "B_________%06d".formatted(index), "C_________%06d".formatted(index), null)).toList();
        var rejected = IntStream.range(0, 8).mapToObj(index -> request(ADD, "D_________%06d".formatted(index), null, reason)).toList();
        show(drivers, List.of(), open, rejected);
        command();
        // when
        IntStream.range(0, 20).forEach(index -> addNew("E_________%06d".formatted(index)));
        // then
        var parts = Stream.concat(response.text.stream(), response.messages.stream().map(PickGatewayMessage::content)).toList();
        assertThat(parts).allSatisfy(part -> assertThat(part.length()).isLessThanOrEqualTo(2000));
        var words = String.join("\n", parts).replace("\\", "");
        var names = Stream.of(drivers.stream().map(LineupChoice::psnId), open.stream().map(RosterView.Request::driver),
                open.stream().map(RosterView.Request::newPsnId), rejected.stream().map(RosterView.Request::driver),
                IntStream.range(0, 20).mapToObj("E_________%06d"::formatted)).flatMap(names1 -> names1).toList();
        assertThat(names).allSatisfy(name -> assertThat(words).containsOnlyOnce(name));
        assertThat(words.split(java.util.regex.Pattern.quote("(" + reason + ")"), -1)).as("complete reasons").hasSize(9);
        assertThat(rows().getLast()).containsExactly("Send 20 changes", "Discard");
    }

    @Test
    void givenMarkupInAReason_whenShown_thenItIsEscaped() {
        // given
        show(List.of(), List.of(), List.of(), List.of(request(ADD, "ABC_Sand", null, "ask @everyone\n**now**")));
        // when
        command();
        // then
        assertThat(response.last().content()).contains("Rejected: add ABC\\_Sand (ask @\u200beveryone \\*\\*now\\*\\*)");
    }

    @ParameterizedTest
    @ValueSource(strings = {"There is no active season", "This channel is not linked to a team of the active season",
            "The Team Manager role is not set up yet. Ask management to enter it in CTC Manager",
            "Only team managers can manage the roster. You need the Team Manager role"})
    void givenAccessIsRefused_whenOpened_thenTheReasonIsShown(String reason) {
        // given
        when(access.authorizeRoster("100", "200", "300")).thenThrow(new RosterAccessException(reason));
        // when
        command();
        // then
        assertThat(response.text).containsExactly(reason + ".");
        verifyNoInteractions(requests);
    }

    @Test
    void givenNoTeamRoleOrNoTeamChannel_whenOpened_thenTheAnswerSaysWhatIsNeeded() {
        // given
        when(access.authorizeRoster("100", "200", "300")).thenThrow(new TeamRoleRequiredException())
                .thenThrow(new BusinessRuleException("Private channel access is unavailable"));
        // when / then
        command();
        assertThat(response.text).containsExactly("You need your team's Discord role to manage the roster.");
        command();
        assertThat(response.text).containsExactly("The roster is unavailable here. Use /roster in your team's private channel.");
        verifyNoInteractions(requests);
    }

    @Test
    void givenTheRoleWasLost_whenGoingOn_thenNothingIsReadOrSent() {
        // given
        command();
        choose("Remove driver", kolb);
        String send = button("Send 1 change");
        when(access.authorizeRoster("100", "200", "300")).thenThrow(new RosterAccessException("Only team managers can manage the roster. You need the Team Manager role"));
        // when
        dispatch(Kind.BUTTON, send, Map.of());
        // then
        assertThat(response.text).containsExactly("Only team managers can manage the roster. You need the Team Manager role.");
        verify(requests, never()).send(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "restored", "foreign", "other season"})
    void givenADialogThatIsNoLongerValid_whenUsed_thenItAsksToStartAgain(String invalid) {
        // given
        command();
        String remove = button("Remove driver");
        when(access.authorizeRoster("100", "200", "301")).thenReturn(actor);
        switch (invalid) {
            case "expired" -> clock.now = clock.now.plus(Duration.ofMinutes(30));
            case "restored" -> epoch.incrementAndGet();
            case "foreign" -> user = "301";
            default -> when(access.authorizeRoster("100", "200", "300"))
                    .thenReturn(new RosterActor("100", "200", "300", UUID.randomUUID(), actor.teamId(), actor.bindingTeamId(), 0));
        }
        // when
        dispatch(Kind.BUTTON, remove, Map.of());
        // then
        assertThat(response.text).containsExactly(EXPIRED);
        assertThat(response.messages).isEmpty();
        verify(requests, times(1)).view(any());
    }

    @Test
    void givenTheVideoGuide_whenRepeatingItsSteps_thenEveryExpectedTextAppears() {
        // given
        var team = Stream.of("Ashby", "Hawke", "Kolb", "Lindqvist", "Marlow", "Reyes", "Tamsin", "Vance").map(name -> stored("NGR_" + name, name)).toList();
        var repository = mock(DriverRepository.class);
        when(repository.findAllWithAliases()).thenReturn(Stream.concat(team.stream(), Stream.of(stored("Halvorsen_GT", "Halvorsen_GT"))).toList());
        var matching = new DriverMatchingService(repository, mock(PsnAliasRepository.class));
        var teams = mock(TeamRepository.class);
        when(teams.findAll()).thenReturn(List.of(new Team("Northgate Racing", "NGR")));
        var real = new DriverSearchService(repository, teams, mock(RaceResultRepository.class), matching, new DriverNameComparison(matching));
        when(search.search(anyString())).thenAnswer(call -> real.search(call.getArgument(0)));
        var active = team.stream().map(driver -> LineupChoice.known(driver, "NGR")).toList();
        show(active, List.of(), List.of(), List.of());
        when(requests.plan(eq(actor), anyList())).thenAnswer(call -> {
            RosterChange change = call.<List<RosterChange>>getArgument(1).getLast();
            var known = repository.findAllWithAliases().stream().filter(driver -> driver.getId().equals(change.driverId())).findFirst();
            return new PlannedRosterChange(change, known.map(Driver::getPsnId).orElse(change.psnId()), "note");
        });
        // when / then
        command(); expect("Active: ");
        add("Halvorsen", ""); expect("These drivers already exist");
        pick("Halvorsen_GT"); expect("add Halvorsen_GT");
        add("NGR_Falk", ""); expect("add NGR_Falk");
        click("Change PSN ID"); expect("Choose the driver whose PSN ID changed");
        pick("NGR_Ashby");
        submit(Map.of("psn", List.of("NGR_Ashby27"))); expect("rename NGR_Ashby");
        click("Remove driver"); expect("Choose the driver to remove");
        pick("NGR_Vance"); expect("remove NGR_Vance");
        var removal = request(REMOVE, "NGR_Vance", null, null);
        show(active, List.of(), List.of(removal), List.of());
        click("Send 4 changes"); expect("4 changes sent");
        when(requests.withdraw(actor, Set.of(removal.id()))).thenReturn(1);
        command(); expect("Waiting for approval");
        click("Withdraw request"); expect("Choose the requests to withdraw");
        pick("remove NGR_Vance"); expect("1 request withdrawn");
    }

    private static Driver stored(String psnId, String name) {
        var driver = new Driver(psnId, name);
        driver.setId(UUID.randomUUID());
        return driver;
    }

    private void expect(String text) { assertThat(plain()).contains(text); }

    private void pick(String label) {
        select(response.last().selection().options().stream().filter(option -> option.label().contains(label)).findFirst().orElseThrow().value());
    }

    private static LineupChoice driver(String psnId) { return new LineupChoice(UUID.randomUUID(), psnId, null, psnId + " · MRL"); }

    private static DriverSearchService.Hit hit(LineupChoice driver) {
        return new DriverSearchService.Hit(driver.driverId(), driver.psnId(), null, driver.psnId() + " · last team MRL (2026)");
    }

    private static RosterView.Request request(RosterRequestKind kind, String driver, String newPsnId, String reason) {
        return new RosterView.Request(UUID.randomUUID(), kind, driver, newPsnId, reason);
    }

    private void show(List<LineupChoice> active, List<LineupChoice> former, List<RosterView.Request> open, List<RosterView.Request> rejected) {
        when(requests.view(actor)).thenReturn(new RosterView("MRL", "Season 2027", active, former, open, rejected));
    }

    private List<RosterChange> planned() {
        var changes = ArgumentCaptor.<List<RosterChange>>captor();
        verify(requests, org.mockito.Mockito.atLeastOnce()).plan(eq(actor), changes.capture());
        return changes.getValue();
    }

    private Collection<UUID> sentIds(int times) {
        var ids = ArgumentCaptor.forClass(UUID.class);
        verify(requests, times(times)).send(eq(actor), ids.capture(), any());
        return Set.copyOf(ids.getAllValues());
    }

    private String plain() { return response.last().content().replace("\\", ""); }
    private List<List<String>> rows() {
        return response.last().buttonRows().stream().map(row -> row.stream().map(PickGatewayMessage.Button::label).collect(Collectors.toList())).toList();
    }
    private List<String> options() { return response.last().selection().options().stream().map(PickGatewayModal.Option::label).toList(); }
    private void command() { dispatch(Kind.COMMAND, "roster", Map.of()); }
    private void addNew(String psnId) { add(psnId, ""); }
    private void rename(LineupChoice driver, String psnId) {
        click("Change PSN ID");
        select(driver.driverId().toString());
        submit(Map.of("psn", List.of(psnId)));
    }

    private void add(String psnId, String name) { click("Add driver"); submit(Map.of("psn", List.of(psnId), "name", List.of(name))); }
    private void choose(String button, LineupChoice driver) { click(button); select(driver.driverId().toString()); }
    private void select(String... values) { dispatch(Kind.SELECT, response.last().selection().id(), Map.of("selection", List.of(values))); }
    private void submit(Map<String, List<String>> values) { dispatch(Kind.MODAL, response.modal.id(), values); }
    private void click(String label) { dispatch(Kind.BUTTON, button(label), Map.of()); }
    private String button(String label) {
        return response.last().buttons().stream().filter(button -> button.label().equals(label)).findFirst().orElseThrow().id();
    }
    private void dispatch(Kind kind, String action, Map<String, List<String>> values) {
        response = new PickInteractionHandlerTest.Response();
        var event = new PickGatewayInteraction("1000", "100", "200", user, kind, action, values, clock.instant(), response);
        handler.onInteraction(event, new PickGatewayReply(response, clock, clock.instant(), epoch::get, work));
    }
}
