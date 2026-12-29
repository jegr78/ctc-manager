package org.ctc.domain.service;

import java.time.temporal.ChronoUnit;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.List;
import org.ctc.admin.dto.PickReviewForm;
import org.ctc.admin.service.MatchdayPickAdminService;
import org.ctc.discord.service.DiscordPostService;
import org.ctc.discord.service.DiscordGlobalConfigService;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Tag("integration")
@AutoConfigureMockMvc
@WithMockUser("test-manager")
class MatchdayPickReviewIT extends PickPersistenceIT {
    @Autowired MatchdayPickAdminService admin;
    @Autowired MockMvc mvc;
    @Autowired DriverRepository drivers;
    @Autowired RaceLineupRepository lineups;
    @Autowired PickSessionEpoch epoch;
    @Autowired DiscordGlobalConfigService globals;
    @MockitoSpyBean DiscordPostService discord;
    @MockitoSpyBean PickTargetService reviewTargets;
    UUID extraDriver;

    @BeforeEach
    void clearPublishingInvocations() { clearInvocations(discord); }

    @AfterEach
    @Override
    void cleanUp() {
        try { verifyNoInteractions(discord); }
        finally {
            super.cleanUp();
            if (extraDriver != null) drivers.deleteById(extraDriver);
        }
    }

    @Test
    void givenLegacyIndividualOpenOrCloseAction_whenPostingNativeForms_thenRejectWithoutAppendingHistory() throws Exception {
        var cutoff = LocalDateTime.of(2020, 1, 1, 12, 0);
        tx.executeWithoutResult(status -> entityManager.find(Race.class, fixture.race().getId()).getMatchday().setPickDeadline(cutoff));
        mvc.perform(get(path())).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Deadline passed")));
        for (var action : List.of(PickReviewForm.Action.OPEN_MISSING, PickReviewForm.Action.CLOSE)) {
            mvc.perform(decision(action, "Test stale individual action").param("actorId", "forged-actor"))
                    .andExpect(status().isOk()).andExpect(model().attributeHasErrors("form"))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("centrally")));
        }
        var current = admin.detail(fixture.race().getId());
        assertThat(current.row().revisionNumber()).isNull();
        assertThat(current.decisions()).isEmpty();
        assertThat(current.row().version()).isZero();
        assertThat(current.row().actions()).isEmpty();
        assertThat(current.row().deadline()).contains("2020-01-01T12:00");
    }

    @Test
    void givenSeasonThatRacesByTime_whenReviewing_thenCompareAndListMinutes() {
        // given
        submit();
        tx.executeWithoutResult(status -> entityManager.find(Race.class, fixture.race().getId()).getMatchday().getSeason()
                .setRaceDistanceUnit(RaceDistanceUnit.MINUTES));
        // when
        var detail = admin.detail(fixture.race().getId());
        // then
        assertThat(detail.comparison()).filteredOn(row -> row.label().equals("Race time")).singleElement()
                .satisfies(row -> assertThat(row.submitted()).isEqualTo(payload.laps() + " min"));
        assertThat(detail.comparison()).noneMatch(row -> row.label().equals("Laps"));
    }

    @Test
    void givenSubmittedPickPastDeadline_whenReturningThenReplacing_thenShowStateHistoryAndRejectStaleApproval() throws Exception {
        // given
        submit(); var stale = decision(PickReviewForm.Action.APPROVE, "Test stale approval reason");
        tx.executeWithoutResult(status -> entityManager.find(Race.class, fixture.race().getId()).getMatchday().setPickDeadline(LocalDateTime.of(2020, 1, 1, 12, 0)));
        mvc.perform(get(path())).andExpect(content().string(org.hamcrest.Matchers.containsString("only submit again with a match deadline exception")));
        // when
        mvc.perform(decision(PickReviewForm.Action.RETURN, "Test <weather> correction")).andExpect(status().is3xxRedirection());
        var returned = admin.detail(fixture.race().getId());
        assertThat(returned.row().state()).isEqualTo(PickState.RETURNED); assertThat(returned.row().matchdayOpen()).isTrue();
        assertThat(returned.returnReason()).isEqualTo("Test <weather> correction");
        assertThatThrownBy(() -> submissions.submit(fixture.race().getId(), 2, UUID.randomUUID(), actor, payload))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("deadline");
        tx.executeWithoutResult(status -> entityManager.find(Race.class, fixture.race().getId()).getMatch()
                .setPickDeadlineOverride(LocalDateTime.of(2035, 1, 1, 12, 0)));
        submissions.submit(fixture.race().getId(), 2, UUID.randomUUID(), actor, payload);
        // then
        mvc.perform(stale).andExpect(status().isOk()).andExpect(model().attributeHasErrors("form"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Test stale approval reason")));
        var current = admin.detail(fixture.race().getId());
        assertThat(current.row().state()).isEqualTo(PickState.SUBMITTED); assertThat(current.row().version()).isEqualTo(3);
        assertThat(current.revisions()).extracting(org.ctc.admin.dto.MatchdayPickView.Revision::number).containsExactly(2, 1);
        mvc.perform(get(path())).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Test &lt;weather&gt; correction")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("<weather>"))));
    }

    @Test
    void givenValidCurrentRevisionAndLineup_whenApproving_thenApplyOnlySettingsAndPreserveSchedulePairingAndLineup() throws Exception {
        // given
        submit();
        UUID lineupId = tx.execute(status -> {
            var driver = helper.createDriver("T-Review-" + UUID.randomUUID(), "Test review driver"); extraDriver = driver.getId();
            return lineups.saveAndFlush(new RaceLineup(entityManager.find(Race.class, fixture.race().getId()), driver,
                    teams.findById(fixture.homeTeam().getId()).orElseThrow())).getId();
        });
        // when
        mvc.perform(decision(PickReviewForm.Action.APPROVE, "Complete setup checked")).andExpect(status().is3xxRedirection());
        // then
        var approved = admin.detail(fixture.race().getId());
        assertThat(approved.row().state()).isEqualTo(PickState.APPROVED); assertThat(approved.row().approvedRevisionNumber()).isEqualTo(1);
        assertThat(approved.row().actions()).containsExactly(PickReviewForm.Action.RETURN); assertThat(approved.row().submittedAfterApproval()).isFalse();
        tx.executeWithoutResult(status -> {
            var saved = entityManager.find(Race.class, fixture.race().getId());
            assertThat(saved.getCar().getId()).isEqualTo(payload.carId()); assertThat(saved.getTrack().getId()).isEqualTo(payload.trackId());
            assertThat(saved.getSettings().getNumberOfLaps()).isEqualTo(payload.laps());
            assertThat(saved.getMatch().getId()).isEqualTo(fixture.match().getId()); assertThat(saved.getDateTime()).isEqualTo(fixture.race().getDateTime());
            assertThat(saved.getMatchday().getId()).isEqualTo(fixture.matchday().getId()); assertThat(saved.getResults()).isEmpty();
            assertThat(lineups.findById(lineupId)).isPresent();
        });
        mvc.perform(decision(PickReviewForm.Action.APPROVE, "Forbidden second approval")).andExpect(status().isOk())
                .andExpect(model().attributeHasErrors("form"));
        assertThat(admin.detail(fixture.race().getId()).row().version()).isEqualTo(2);
    }

    @Test
    void givenOnlyTheDefaultPitStops_whenApproving_thenNoReplacementConsentIsNeeded() throws Exception {
        // given
        submit();
        tx.executeWithoutResult(status -> {
            var race = entityManager.find(Race.class, fixture.race().getId()); var setup = new RaceSettings(race);
            setup.setNumberOfRequiredPitStops(0); race.setSettings(setup); entityManager.persist(setup);
        });
        assertThat(admin.detail(fixture.race().getId()).requiresReplacement()).isFalse();
        // when
        mvc.perform(decision(PickReviewForm.Action.APPROVE, "Test approval")).andExpect(status().is3xxRedirection());
        // then
        assertThat(admin.detail(fixture.race().getId()).row().state()).isEqualTo(PickState.APPROVED);
    }

    @Test
    void givenDifferingPreconfiguredSettings_whenApproving_thenRequireExplicitReplacementAndCurrentFingerprint() throws Exception {
        // given
        submit();
        tx.executeWithoutResult(status -> {
            var race = entityManager.find(Race.class, fixture.race().getId()); var setup = new RaceSettings(race);
            setup.setNumberOfLaps(99); race.setSettings(setup); entityManager.persist(setup);
        });
        assertThat(admin.detail(fixture.race().getId()).requiresReplacement()).isTrue();
        // when / then
        mvc.perform(decision(PickReviewForm.Action.APPROVE, "Replacement not yet approved")).andExpect(status().isOk())
                .andExpect(model().attributeHasErrors("form")).andExpect(content().string(org.hamcrest.Matchers.containsString("replace consent")));
        var changedAfterForm = decision(PickReviewForm.Action.APPROVE, "Test explicit replacement").param("replaceExisting", "true");
        tx.executeWithoutResult(status -> entityManager.find(Race.class, fixture.race().getId()).getSettings().setWeather("Test later management work"));
        mvc.perform(changedAfterForm).andExpect(status().isOk()).andExpect(model().attributeHasErrors("form"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Internal settings changed")));
        assertThat(admin.detail(fixture.race().getId()).row().state()).isEqualTo(PickState.SUBMITTED);
        mvc.perform(decision(PickReviewForm.Action.APPROVE, "Explicit replacement checked").param("replaceExisting", "true"))
                .andExpect(status().is3xxRedirection());
        assertThat(admin.detail(fixture.race().getId()).row().state()).isEqualTo(PickState.APPROVED);
    }

    @Test
    void givenApprovedRevision_whenTheTeamWantsAChange_thenItNeedsAReturnAndTheRaceKeepsItsSettingsUntilApprovedAgain() throws Exception {
        // given
        submit(); mvc.perform(decision(PickReviewForm.Action.APPROVE, "Original approved")).andExpect(status().is3xxRedirection());
        var changed = new PickPayload(payload.trackId(), payload.carId(), payload.carPoolEntryId(), 22, payload.tyreWear(),
                payload.fuelConsumption(), payload.refuelingSpeed(), payload.initialFuel(), payload.requiredPitStops(),
                payload.timeProgressionMode(), payload.timeProgressionMultiplier(), payload.weather(), payload.timeOfDay(),
                payload.availableTyres(), payload.mandatoryTyres());
        // when / then
        assertThatThrownBy(() -> submissions.submit(fixture.race().getId(), 2, UUID.randomUUID(), actor, changed))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("Approved picks are locked");
        mvc.perform(decision(PickReviewForm.Action.RETURN, "Test return after approval")).andExpect(status().is3xxRedirection());
        var returned = admin.detail(fixture.race().getId());
        assertThat(returned.row().state()).isEqualTo(PickState.RETURNED);
        assertThat(returned.row().approvedRevisionNumber()).isEqualTo(1);
        mvc.perform(get(path())).andExpect(content().string(org.hamcrest.Matchers.containsString("Management returned the approved picks")));
        // when
        submissions.submit(fixture.race().getId(), 3, UUID.randomUUID(), actor, changed);
        // then
        var resubmitted = admin.detail(fixture.race().getId());
        assertThat(resubmitted.row().state()).isEqualTo(PickState.SUBMITTED);
        assertThat(resubmitted.row().submittedAfterApproval()).isTrue();
        assertThat(resubmitted.row().stateLabel()).isEqualTo("SUBMITTED after approval");
        assertThat(resubmitted.row().approvedRevisionNumber()).isEqualTo(1);
        tx.executeWithoutResult(status -> assertThat(entityManager.find(Race.class, fixture.race().getId()).getSettings().getNumberOfLaps())
                .as("the race keeps the approved revision").isEqualTo(payload.laps()));
        mvc.perform(get(path())).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("submitted a new revision after approval")));
        mvc.perform(decision(PickReviewForm.Action.APPROVE, "Second revision approved").param("replaceExisting", "true"))
                .andExpect(status().is3xxRedirection());
        tx.executeWithoutResult(status -> assertThat(entityManager.find(Race.class, fixture.race().getId()).getSettings().getNumberOfLaps()).isEqualTo(22));
    }

    @Test
    void givenOtherLegWithResults_whenSubmittingAndApprovingLongTimeOfDay_thenApplyTheCompletePick() throws Exception {
        // given
        tx.executeWithoutResult(status -> {
            var open = entityManager.find(Race.class, fixture.race().getId());
            var raced = helper.createRace(open.getMatchday(), open.getMatch());
            raced.setDateTime(open.getDateTime().minus(1, ChronoUnit.DAYS));
            var driver = helper.createDriver("T-Review-leg-" + UUID.randomUUID(), "Test leg driver"); extraDriver = driver.getId();
            var result = new RaceResult(raced, driver, 1, 1, false); entityManager.persist(result); raced.getResults().add(result);
            open.getMatch().setHomeScore(20); open.getMatch().setAwayScore(0);
        });
        String time = "Late afternoon ".repeat(17);
        var longTime = new PickPayload(payload.trackId(), payload.carId(), payload.carPoolEntryId(), payload.laps(), payload.tyreWear(),
                payload.fuelConsumption(), payload.refuelingSpeed(), payload.initialFuel(), payload.requiredPitStops(),
                payload.timeProgressionMode(), payload.timeProgressionMultiplier(), payload.weather(), time,
                payload.availableTyres(), payload.mandatoryTyres());
        // when
        submissions.submit(fixture.race().getId(), 0, UUID.randomUUID(), actor, longTime);
        mvc.perform(decision(PickReviewForm.Action.APPROVE, "Open leg checked")).andExpect(status().is3xxRedirection());
        // then
        assertThat(time).as("the test value uses the full pick length").hasSize(255);
        assertThat(admin.detail(fixture.race().getId()).row().state()).isEqualTo(PickState.APPROVED);
        tx.executeWithoutResult(status -> assertThat(entityManager.find(Race.class, fixture.race().getId()).getSettings().getTimeOfDay())
                .as("the race settings keep the complete time").isEqualTo(time));
    }

    @ParameterizedTest
    @ValueSource(strings = {"results", "decided", "reoriented", "eligibility"})
    void givenInvalidatedTargetOrSelection_whenApproving_thenPreserveSubmissionAndInternalSetup(String invalid) throws Exception {
        // given
        if (invalid.equals("reoriented")) {
            tx.executeWithoutResult(status -> {
                var returning = entityManager.find(Race.class, fixture.race().getId());
                var outbound = helper.createRace(returning.getMatchday(), returning.getMatch()); outbound.setDateTime(returning.getDateTime());
                returning.setDateTime(returning.getDateTime().plus(1, ChronoUnit.DAYS));
                returning.setHomeTeamOverride(fixture.awayTeam()); returning.setAwayTeamOverride(fixture.homeTeam());
            });
            actor = new org.ctc.domain.picks.AuthorizedPickActor(fixture.race().getId(), fixture.season().getId(), fixture.awayTeam().getId(), "12345");
        }
        submit(); var request = decision(PickReviewForm.Action.APPROVE, "Test invalidated approval");
        tx.executeWithoutResult(status -> {
            var race = entityManager.find(Race.class, fixture.race().getId());
            switch (invalid) {
                case "results" -> {
                    var driver = helper.createDriver("T-Review-result-" + UUID.randomUUID(), "Test result driver"); extraDriver = driver.getId();
                    var result = new RaceResult(race, driver, 1, 1, false); entityManager.persist(result); race.getResults().add(result);
                }
                case "decided" -> race.getMatch().setHomeScore(0);
                case "reoriented" -> { race.setHomeTeamOverride(fixture.homeTeam()); race.setAwayTeamOverride(fixture.awayTeam()); }
                case "eligibility" -> race.getMatchday().getSeason().getCars().removeIf(car -> car.getId().equals(payload.carId()));
                default -> throw new AssertionError();
            }
        });
        // when / then
        mvc.perform(request).andExpect(status().isOk()).andExpect(model().attributeHasErrors("form"));
        assertThat(admin.detail(fixture.race().getId()).row().state()).isEqualTo(PickState.SUBMITTED);
        tx.executeWithoutResult(status -> assertThat(entityManager.find(Race.class, fixture.race().getId()).getSettings()).isNull());
    }

    @Test
    void givenDatabaseFailureAtApprovalCommit_whenSaving_thenRollbackSettingsApprovalAndDecisionTogether() {
        // given
        submit(); var form = admin.reviewForm(admin.detail(fixture.race().getId())); form.setReason("Test commit rollback");
        doAnswer(invocation -> {
            var locked = invocation.callRealMethod();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    entityManager.flush();
                    assertThat(entityManager.find(Race.class, fixture.race().getId()).getSettings().getNumberOfLaps()).isEqualTo(12);
                    throw new DataIntegrityViolationException("Test approval commit failure");
                }
            }); return locked;
        }).when(AopTestUtils.<PickTargetService>getUltimateTargetObject(reviewTargets)).lockForManagement(eq(fixture.race().getId()), any());
        // when / then
        assertThatThrownBy(() -> admin.decide(fixture.race().getId(), form, () -> "test-manager")).isInstanceOf(DataIntegrityViolationException.class);
        var current = admin.detail(fixture.race().getId());
        assertThat(current.row().state()).isEqualTo(PickState.SUBMITTED); assertThat(current.row().version()).isEqualTo(1);
        assertThat(current.decisions()).isEmpty();
        tx.executeWithoutResult(status -> assertThat(entityManager.find(Race.class, fixture.race().getId()).getSettings()).isNull());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(CarCategory.class)
    void givenSelectedCarClassification_whenReviewingAndApproving_thenShowTheSameGt7FilterInInternalSettings(CarCategory category) throws Exception {
        assertCategoryReview(category);
    }

    @Test
    void givenExistingResultWebhook_whenRenderingCategoryReview_thenAllowOnlyItsReadLookup() throws Exception {
        // given
        var config = globals.getOrInitialize();
        String previous = config.getRaceResultsForumWebhookUrl();
        try {
            tx.executeWithoutResult(status -> entityManager.find(DiscordGlobalConfig.class, config.getId())
                    .setRaceResultsForumWebhookUrl("https://discord.com/api/webhooks/123456789012345678/test-only-token"));
            // when / then
            assertCategoryReview(CarCategory.GR_3);
        } finally {
            tx.executeWithoutResult(status -> entityManager.find(DiscordGlobalConfig.class, config.getId()).setRaceResultsForumWebhookUrl(previous));
        }
    }

    private void assertCategoryReview(CarCategory category) throws Exception {
        // given
        tx.executeWithoutResult(status -> entityManager.find(Car.class, payload.carId()).setCategory(category));
        submit();
        String expected = switch (category) {
            case GR_1 -> "Gr.1"; case GR_2 -> "Gr.2"; case GR_3 -> "Gr.3"; case GR_4 -> "Gr.4"; case GR_B -> "Gr.B";
            case GR_N, GR_X -> "—";
        };
        // when
        var comparison = admin.detail(fixture.race().getId()).comparison();
        // then
        assertThat(comparison).anySatisfy(value -> {
            assertThat(value.label()).isEqualTo("Filter by Category");
            assertThat(value.existing()).isEqualTo("—"); assertThat(value.submitted()).isEqualTo(expected);
        });
        mvc.perform(decision(PickReviewForm.Action.APPROVE, "Test GT7 category review")).andExpect(status().is3xxRedirection());
        assertThat(admin.detail(fixture.race().getId()).comparison()).anySatisfy(value -> {
            assertThat(value.label()).isEqualTo("Filter by Category");
            assertThat(value.existing()).isEqualTo(expected); assertThat(value.submitted()).isEqualTo(expected);
            assertThat(value.changed()).isFalse();
        });
        verifyNoInteractions(discord);
        String webhook = globals.getOrInitialize().getRaceResultsForumWebhookUrl();
        var response = mvc.perform(get("/admin/races/" + fixture.race().getId())).andExpect(status().isOk()).andReturn();
        var document = org.jsoup.Jsoup.parse(response.getResponse().getContentAsString());
        assertThat(document.select(".detail-fields .label").stream().filter(label -> label.text().equals("Filter by Category"))
                .findFirst().orElseThrow().nextElementSibling().text()).isEqualTo(expected);
        verify(discord).canPostRaceResultToForum(argThat(race -> race.getId().equals(fixture.race().getId())), any());
        if (webhook != null && !webhook.isBlank()) verify(discord).resolveAnnouncementChannelId(webhook);
        verifyNoMoreInteractions(discord); clearInvocations(discord);
    }

    @Test
    void givenSubmittedPickAndNativeOverviewFilters_whenLoading_thenKeepExactSeasonMatchdayStateAndTarget() throws Exception {
        // given
        submit();
        // when
        var overview = admin.overview(fixture.season().getId(), fixture.matchday().getId(), PickState.SUBMITTED);
        // then
        assertThat(overview.rows()).hasSize(1); assertThat(overview.rows().getFirst().raceId()).isEqualTo(fixture.race().getId());
        assertThat(overview.rows().getFirst().label()).contains(fixture.matchday().getLabel()).doesNotContain("Race 1");
        assertThat(admin.overview(fixture.season().getId(), fixture.matchday().getId(), PickState.MISSING).rows()).isEmpty();
        assertThatThrownBy(() -> admin.overview(UUID.randomUUID(), fixture.matchday().getId(), null)).isInstanceOf(BusinessRuleException.class);
        mvc.perform(get("/admin/matchday-picks").param("seasonId", fixture.season().getId().toString())
                        .param("matchdayId", fixture.matchday().getId().toString()).param("state", "SUBMITTED"))
                .andExpect(status().isOk()).andExpect(view().name("admin/matchday-picks"))
                .andExpect(model().attribute("selectedSeasonId", fixture.season().getId()));
    }

    @Test
    void givenSubmittedTargetChangedToBye_whenLoadingReview_thenKeepOverviewReadableWithoutOfferingDecisions() {
        // given
        submit();
        tx.executeWithoutResult(status -> {
            var race = entityManager.find(Race.class, fixture.race().getId()); race.getMatch().setBye(true); race.getMatch().setAwayTeam(null);
        });
        // when / then
        assertThatCode(() -> admin.overview(fixture.season().getId(), fixture.matchday().getId(), null)).doesNotThrowAnyException();
        var row = admin.overview(fixture.season().getId(), fixture.matchday().getId(), null).rows().getFirst();
        assertThat(row.label()).contains("Bye"); assertThat(row.actions()).isEmpty();
        assertThatCode(() -> admin.detail(fixture.race().getId())).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"approval", "return"})
    void givenManagementFormOpenedBeforeRestore_whenPostingAfterRestore_thenRejectWithoutChangingRestoredState(String kind) throws Exception {
        // given
        submit();
        var action = kind.equals("approval") ? PickReviewForm.Action.APPROVE : PickReviewForm.Action.RETURN;
        MockHttpServletRequestBuilder request = decision(action, "Test pre-restore " + kind);
        long version = admin.detail(fixture.race().getId()).row().version();
        epoch.afterRestore(null);
        // when / then
        mvc.perform(request).andExpect(status().isOk()).andExpect(model().attributeHasErrors("form"));
        assertThat(admin.detail(fixture.race().getId()).row().version()).isEqualTo(version);
        mvc.perform(decision(action, "Test explicitly reloaded " + kind)).andExpect(status().is3xxRedirection());
        assertThat(admin.detail(fixture.race().getId()).row().version()).isEqualTo(version + 1);
    }

    void submit() { submissions.submit(fixture.race().getId(), 0, UUID.randomUUID(), actor, payload); }
    String path() { return "/admin/matchday-picks/" + fixture.race().getId(); }
    MockHttpServletRequestBuilder decision(PickReviewForm.Action action, String reason) {
        var detail = admin.detail(fixture.race().getId());
        var form = admin.reviewForm(detail);
        var request = post(path() + "/decision").param("action", action.name()).param("reason", reason)
                .param("expectedVersion", form.getExpectedVersion().toString()).param("settingsFingerprint", form.getSettingsFingerprint())
                .param("expectedGeneration", form.getExpectedGeneration().toString());
        if (detail.row().revisionNumber() != null) request.param("revisionNumber", detail.row().revisionNumber().toString());
        return request;
    }
}
