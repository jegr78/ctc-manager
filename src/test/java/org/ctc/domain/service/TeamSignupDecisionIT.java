package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assertj.core.groups.Tuple;
import org.ctc.TestHelper;
import org.ctc.admin.dto.SignupReviewForm;
import org.ctc.admin.dto.SignupTeamOptions;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.testsupport.ConcurrentAttempts;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Commits its data, because locks and stored files only show across transactions. */
@CtcDevSpringBootContext
@Tag("integration")
class TeamSignupDecisionIT {
    private static final String USER_ID = "123456789012345678";
    private static final String OTHER_ID = "223456789012345678";

    @Autowired TeamSignupDecisionService service;
    @Autowired TeamSignupRepository signups;
    @Autowired SeasonManagementService seasonService;
    @Autowired SeasonRepository seasons;
    @Autowired SeasonTeamRepository seasonTeams;
    @Autowired TeamRepository teams;
    @Autowired FileStorageService files;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    private final String suffix = UUID.randomUUID().toString().substring(0, 5);
    private final String name = "Test Decision " + suffix;
    private final String shortName = "T-" + suffix;
    private Season season;

    @BeforeEach
    void createSeason() {
        season = seasonService.save(null, "Test Signup Decision " + suffix, 2091, 1, "", false);
    }

    @AfterEach
    void removeData() {
        tx.executeWithoutResult(status -> {
            jdbc.update("delete from phase_teams where phase_id in (select id from season_phases where season_id = ?)", season.getId());
            signups.deleteAll(signups.findBySeasonId(season.getId()));
            signups.flush();
            seasons.findById(season.getId()).ifPresent(helper::deleteSeasonCascade);
            seasons.flush();
            var own = teams.findAll().stream().filter(team -> team.getName().contains(suffix)).toList();
            own.forEach(team -> files.deleteFolderAfterCommit("teams/" + team.getId()));
            teams.deleteAll(own.stream().filter(Team::isSubTeam).toList());
            teams.flush();
            teams.deleteAll(own.stream().filter(team -> !team.isSubTeam()).toList());
        });
        helper.deleteCreated();
    }

    @Test
    void givenCorrectedSignup_whenApprovingItAsNewTeam_thenTeamSeasonEntryAndPeopleAreCreated() throws Exception {
        // given
        var id = signup(true);
        var form = form(id, SignupReviewForm.NEW_TEAM);
        form.setName(" Test  Corrected " + suffix);
        form.setAccentColor(" ");
        form.getPeople().get(1).setName("Test Changed");
        form.getPeople().get(1).setRole(TeamRole.BROADCASTER);
        var before = Instant.now().minusSeconds(1);

        // when
        var seasonTeamId = service.approve(id, form).getId();

        // then
        var team = team(seasonTeamId);
        assertThat(team.getName()).isEqualTo("Test Corrected " + suffix);
        assertThat(team.getShortName()).isEqualTo(shortName);
        assertThat(team.isSubTeam()).isFalse();
        assertThat(team.getPrimaryColor()).isEqualTo("#112233");
        assertThat(team.getSecondaryColor()).isNull();
        assertThat(team.getAccentColor()).isNull();
        assertThat(team.getLogoUrl()).startsWith("/uploads/teams/" + team.getId() + "/").endsWith(".png");
        assertThat(files.hasContent(team.getLogoUrl(), TestImages.png(10, 10))).isTrue();
        var place = seasonTeams.findById(seasonTeamId).orElseThrow();
        assertThat(List.of(place.getPrimaryColor() == null, place.getLogoUrl() == null)).containsOnly(true);
        assertThat(phaseTeams()).containsExactly(team.getId());
        assertThat(people(seasonTeamId)).containsExactly(tuple(TeamRole.MANAGER, "Test Manager", USER_ID), tuple(TeamRole.BROADCASTER, "Test Changed", null));
        var stored = signups.findById(id).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(SignupStatus.APPROVED);
        assertThat(stored.getName()).isEqualTo("Test Corrected " + suffix);
        assertThat(stored.getDecidedAt()).isBetween(before, Instant.now().plusSeconds(1));
        assertThat(stored.getSeasonTeam().getId()).isEqualTo(seasonTeamId);
        assertThat(tx.<String>execute(status -> signups.findById(id).orElseThrow().getPeople().getFirst().getDiscordUserId())).isEqualTo(USER_ID);

        // when
        signups.deleteById(id);

        // then
        assertThat(files.resolve("/uploads/signups/" + id)).doesNotExist();
        assertThat(files.exists(team.getLogoUrl())).as("the team keeps its own file").isTrue();
    }

    @Test
    void givenParentTeam_whenApprovingANewTeamBelowIt_thenOnlyTheNewTeamJoinsThePhase() {
        // given
        var parent = helper.createTeam("Test Parent " + suffix, "P" + suffix);
        parent.setLogoUrl("/uploads/teams/test-parent.png");
        parent.setAccentColor("#445566");
        teams.save(parent);
        var id = signup(false);
        var form = form(id, SignupReviewForm.NEW_TEAM);
        form.setParentTeamId(parent.getId());
        form.setAccentColor(" ");

        // when
        var team = team(service.approve(id, form).getId());

        // then
        assertThat(team.getParentTeam().getId()).isEqualTo(parent.getId());
        assertThat(team.getPrimaryColor()).isEqualTo("#112233");
        assertThat(team.getAccentColor()).as("inherited").isEqualTo("#445566");
        assertThat(team.getLogoUrl()).as("inherited").isEqualTo("/uploads/teams/test-parent.png");
        assertThat(teamsOfSeason()).containsExactlyInAnyOrder(parent.getId(), team.getId());
        assertThat(phaseTeams()).containsExactly(team.getId());
    }

    @Test
    void givenKnownTeam_whenApprovingWithoutTicks_thenItJoinsAndKeepsItsLook() {
        // given
        var known = knownTeam();
        var id = signup(true);
        var form = form(id, known.getId().toString());
        assertThat(List.of(form.isUseColors(), form.isUseLogo())).as("preselected, because the signup gives both").containsOnly(true);
        form.setUseColors(false);
        form.setUseLogo(false);

        // when
        var seasonTeamId = service.approve(id, form).getId();

        // then
        var place = seasonTeams.findById(seasonTeamId).orElseThrow();
        assertThat(place.getPrimaryColor()).isNull();
        assertThat(place.getLogoUrl()).isNull();
        assertUnchanged(known);
        assertThat(teams.findAll()).filteredOn(team -> team.getName().contains(suffix)).hasSize(1);
        assertThat(phaseTeams()).containsExactly(known.getId());
    }

    @Test
    void givenKnownTeamInTheSeason_whenApprovingWithTicks_thenOnlyTheSeasonGetsTheGivenColorsAndTheLogo() throws Exception {
        // given
        var known = knownTeam();
        seasonService.addTeamToSeason(season.getId(), known.getId());
        var place = seasonTeams.findBySeasonIdAndTeamId(season.getId(), known.getId()).orElseThrow();
        var previousLogo = files.storeBytes("season-teams", place.getId(), "old.png", TestImages.png(5, 5));
        place.setLogoUrl(previousLogo);
        place.setPrimaryColor("#aaaaaa");
        place.setSecondaryColor("#bbbbbb");
        seasonTeams.save(place);
        var id = signup(true);
        var form = form(id, known.getId().toString());
        form.setUseColors(true);
        form.setUseLogo(true);

        // when
        service.approve(id, form);

        // then
        var changed = seasonTeams.findById(place.getId()).orElseThrow();
        assertThat(changed.getPrimaryColor()).isEqualTo("#112233");
        assertThat(changed.getSecondaryColor()).as("a color the signup does not give stays").isEqualTo("#bbbbbb");
        assertThat(changed.getAccentColor()).isEqualTo("#445566");
        assertThat(changed.getLogoUrl()).startsWith("/uploads/season-teams/" + place.getId() + "/");
        assertThat(files.hasContent(changed.getLogoUrl(), TestImages.png(10, 10))).isTrue();
        assertThat(files.exists(previousLogo)).isFalse();
        assertUnchanged(known);
    }

    @Test
    void givenTeamInTheSeasonWithPeople_whenApproving_thenTheyStayAndOnlyNewOnesFollow() {
        // given
        var known = knownTeam();
        seasonService.addTeamToSeason(season.getId(), known.getId());
        var placeId = seasonTeams.findBySeasonIdAndTeamId(season.getId(), known.getId()).orElseThrow().getId();
        seasonService.savePeople(placeId, List.of(new PersonInput(null, TeamRole.BROADCASTER, "Test Caster", null),
                new PersonInput(null, TeamRole.MANAGER, "TEST manager", null), new PersonInput(null, TeamRole.STEWARD, "Test Steward", OTHER_ID)));
        var id = signup(false);
        var form = form(id, known.getId().toString());
        form.getPeople().get(1).setDiscordUserId("323456789012345678");

        // when
        var approved = service.approve(id, form).getId();

        // then
        assertThat(approved).isEqualTo(placeId);
        assertThat(people(placeId)).containsExactly(tuple(TeamRole.BROADCASTER, "Test Caster", null), tuple(TeamRole.MANAGER, "TEST manager", USER_ID),
                tuple(TeamRole.STEWARD, "Test Steward", OTHER_ID), tuple(TeamRole.STEWARD, "Test Steward", "323456789012345678"));
        assertThat(phaseTeams()).containsExactly(known.getId());
    }

    @Test
    void givenIncompleteOrInvalidForm_whenApproving_thenTheFieldIsNamedAndNothingChanges() {
        // given
        var id = signup(true);
        var sub = helper.createSubTeam("Test Sub " + suffix, "S" + suffix, helper.createTeam("Test Parent " + suffix, "P" + suffix));

        // when / then
        refused(id, "people", form -> form.getPeople().getFirst().setDiscordUserId(" "));
        refused(id, "teamChoice", form -> form.setTeamChoice(null));
        refused(id, "teamChoice", form -> form.setTeamChoice("other"));
        refused(id, "teamChoice", form -> form.setTeamChoice(UUID.randomUUID().toString()));
        refused(id, "parentTeamId", form -> form.setParentTeamId(UUID.randomUUID()));
        refused(id, "parentTeamId", form -> form.setParentTeamId(sub.getId()));
        refused(id, "name", form -> form.setName(" "));
        refused(id, "shortName", form -> form.setShortName("x".repeat(11)));
        refused(id, "accentColor", form -> form.setAccentColor("red"));
        refused(id, "people[1].name", form -> form.getPeople().get(1).setName("Private\u200B"));
        refused(id, "people[1].role", form -> form.getPeople().get(1).setRole(null));
        refused(id, "people[1].discordName", form -> form.getPeople().get(1).setDiscordName("d".repeat(65)));
        refused(id, "people[0].discordUserId", form -> form.getPeople().getFirst().setDiscordUserId("12345"));
        assertThat(teamsOfSeason()).isEmpty();
        assertThat(teams.findAll()).noneMatch(team -> team.getName().equals(name));
        assertThat(signups.findById(id).orElseThrow().getStatus()).isEqualTo(SignupStatus.OPEN);
    }

    @Test
    void givenEnteredSignupWithoutDiscordName_whenRejectingReopeningAndApproving_thenNoUserIdIsNeededUnlessANameIsAdded() {
        // given
        var id = signup(true);
        tx.executeWithoutResult(status -> signups.findById(id).orElseThrow().getPeople().forEach(person -> person.setDiscordName(null)));
        service.reject(id, null);
        service.reopen(id);
        refused(id, "people", form -> {
            form.getPeople().getFirst().setDiscordUserId(null);
            form.getPeople().getFirst().setDiscordName("added.later");
        });
        var form = form(id, SignupReviewForm.NEW_TEAM);
        form.getPeople().getFirst().setDiscordUserId(null);

        // when
        var place = service.approve(id, form);

        // then
        assertThat(people(place.getId())).containsExactly(tuple(TeamRole.MANAGER, "Test Manager", null), tuple(TeamRole.STEWARD, "Test Steward", null));
    }

    @Test
    void givenDiscordNameThatIsClearedOnTheReviewPage_whenApprovingWithoutUserId_thenTheTeamJoins() {
        // given
        var id = signup(false);
        var form = form(id, SignupReviewForm.NEW_TEAM);
        form.getPeople().forEach(person -> {
            person.setDiscordName(null);
            person.setDiscordUserId(null);
        });

        // when
        var place = service.approve(id, form);

        // then
        assertThat(people(place.getId())).containsExactly(tuple(TeamRole.MANAGER, "Test Manager", null), tuple(TeamRole.STEWARD, "Test Steward", null));
    }

    @Test
    void givenEnteredSignupWithoutPeople_whenApproving_thenTheTeamJoinsWithoutAny() {
        // given
        var id = signup(false);
        tx.executeWithoutResult(status -> signups.findById(id).orElseThrow().getPeople().clear());
        var form = tx.execute(status -> SignupReviewForm.of(signups.findById(id).orElseThrow(), List.of()));

        // when
        var place = service.approve(id, form);

        // then
        assertThat(people(place.getId())).isEmpty();
        assertThat(teamsOfSeason()).hasSize(1);
    }

    @Test
    void givenFormWithSurplusOrMissingPeople_whenApproving_thenItIsRefused() {
        // given
        var id = signup(false);
        var missing = form(id, SignupReviewForm.NEW_TEAM);
        missing.getPeople().removeLast();
        var surplus = form(id, SignupReviewForm.NEW_TEAM);
        surplus.getPeople().add(new SignupReviewForm.Person());

        // when / then
        for (var form : List.of(missing, surplus)) {
            assertThatThrownBy(() -> service.approve(id, form)).isInstanceOf(BusinessRuleException.class)
                    .hasMessage("The people on this page do not match the signup. Reload the page and try again.");
        }
        assertThat(teamsOfSeason()).isEmpty();
    }

    @Test
    void givenApprovedSignup_whenDecidingAgain_thenNothingChanges() {
        // given
        var id = signup(true);
        service.approve(id, form(id, SignupReviewForm.NEW_TEAM));

        // when / then
        var again = form(id, SignupReviewForm.NEW_TEAM);
        assertThatThrownBy(() -> service.approve(id, again)).isInstanceOf(BusinessRuleException.class).hasMessage("This signup is already approved.");
        assertThatThrownBy(() -> service.reject(id, "late")).isInstanceOf(BusinessRuleException.class).hasMessage("This signup is already approved.");
        assertThatThrownBy(() -> service.reopen(id)).isInstanceOf(BusinessRuleException.class).hasMessage("Only a rejected signup can be reopened.");
        assertThatThrownBy(() -> service.delete(id)).isInstanceOf(BusinessRuleException.class).hasMessage("Only a rejected signup can be deleted.");
        assertThat(teamsOfSeason()).hasSize(1);
        assertThat(signups.findById(id).orElseThrow().getInternalReason()).isNull();
    }

    @Test
    void givenTwoTabs_whenBothApproveTheSameSignupAsNewTeam_thenOneTeamIsCreatedAndTheSecondIsTold() throws Exception {
        // given
        var id = signup(true);
        var first = form(id, SignupReviewForm.NEW_TEAM);
        var second = form(id, SignupReviewForm.NEW_TEAM);

        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.approve(id, first), () -> service.approve(id, second));

        // then
        assertThat(failure).isInstanceOf(BusinessRuleException.class).hasMessage("This signup is already approved.");
        assertThat(teams.findAll()).filteredOn(team -> team.getName().equals(name)).hasSize(1);
        assertThat(teamsOfSeason()).hasSize(1);
        assertThat(phaseTeams()).hasSize(1);
    }

    @Test
    void givenTwoSignupsOfOneTeam_whenBothAreApprovedAtTheSameTime_thenTheyShareOneSeasonEntry() throws Exception {
        // given
        var known = knownTeam();
        var one = signup(false);
        var two = signup(false);

        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.approve(one, form(one, known.getId().toString())),
                () -> service.approve(two, form(two, known.getId().toString())));

        // then
        assertThat(failure).isNull();
        assertThat(teamsOfSeason()).containsExactly(known.getId());
        assertThat(people(seasonTeams.findBySeasonIdAndTeamId(season.getId(), known.getId()).orElseThrow().getId())).hasSize(2);
    }

    @Test
    void givenApproval_whenTheTransactionRollsBack_thenNoFileOfTheTeamStays() throws Exception {
        // given
        var id = signup(true);
        var before = storedFiles();

        // when
        var during = tx.execute(status -> {
            var logo = service.approve(id, form(id, SignupReviewForm.NEW_TEAM)).getTeam().getLogoUrl();
            status.setRollbackOnly();
            return files.exists(logo);
        });

        // then
        assertThat(during).as("the file was written").isTrue();
        assertThat(storedFiles()).isEqualTo(before);
        assertThat(signups.findById(id).orElseThrow().getStatus()).isEqualTo(SignupStatus.OPEN);
    }

    @Test
    void givenSignupWhoseLogoFileIsMissing_whenApproving_thenTheTeamHasNoLogo() {
        // given
        var id = signup(true);
        files.delete(signups.findById(id).orElseThrow().getLogoUrl());

        // when
        var team = team(service.approve(id, form(id, SignupReviewForm.NEW_TEAM)).getId());

        // then
        assertThat(team.getLogoUrl()).isNull();
    }

    @Test
    void givenOpenSignup_whenRejectingReopeningAndDeleting_thenOnlyTheRejectedOneGoesWithItsLogo() {
        // given
        var id = signup(true);
        var folder = files.resolve("/uploads/signups/" + id);

        // when / then
        assertThatThrownBy(() -> service.delete(id)).isInstanceOf(BusinessRuleException.class).hasMessage("Only a rejected signup can be deleted.");
        assertThatThrownBy(() -> service.reopen(id)).isInstanceOf(BusinessRuleException.class).hasMessage("Only a rejected signup can be reopened.");
        assertThatThrownBy(() -> service.reject(id, "r".repeat(501))).isInstanceOfSatisfying(SignupRejectedException.class,
                refused -> assertThat(refused.getField()).isEqualTo("reason"));

        // when
        service.reject(id, " Too late\r\nfor 2027 ");

        // then
        var rejected = signups.findById(id).orElseThrow();
        assertThat(rejected.getStatus()).isEqualTo(SignupStatus.REJECTED);
        assertThat(rejected.getInternalReason()).isEqualTo("Too late\nfor 2027");
        assertThat(rejected.getDecidedAt()).isNotNull();
        assertThatThrownBy(() -> service.approve(id, form(id, SignupReviewForm.NEW_TEAM))).isInstanceOf(BusinessRuleException.class)
                .hasMessage("This signup is already rejected.");

        // when
        service.reopen(id);

        // then
        var reopened = signups.findById(id).orElseThrow();
        assertThat(reopened.getStatus()).isEqualTo(SignupStatus.OPEN);
        assertThat(reopened.getDecidedAt()).isNull();
        assertThat(reopened.getInternalReason()).isNull();

        // when
        service.reject(id, " ");
        tx.executeWithoutResult(status -> {
            service.delete(id);
            status.setRollbackOnly();
        });

        // then
        assertThat(signups.findById(id).orElseThrow().getInternalReason()).isNull();
        assertThat(folder).isNotEmptyDirectory();

        // when
        service.delete(id);

        // then
        assertThat(signups.existsById(id)).isFalse();
        assertThat(folder).doesNotExist();
        assertThatThrownBy(() -> service.delete(id)).isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    void givenOpenSignupsTheOwnerSaw_whenRejectingThemTogether_thenLaterDecidedAndForeignOnesStay() {
        // given
        var first = signup(true);
        var second = signup(false);
        var late = signup(false);
        var approved = signup(false);
        service.approve(approved, form(approved, SignupReviewForm.NEW_TEAM));

        // when
        int rejected = service.rejectOpen(season.getId(), List.of(first, second, approved, UUID.randomUUID()), " flood ");

        // then
        assertThat(rejected).isEqualTo(2);
        assertThat(List.of(first, second)).allSatisfy(id -> assertThat(signups.findById(id).orElseThrow())
                .returns(SignupStatus.REJECTED, TeamSignup::getStatus).returns("flood", TeamSignup::getInternalReason)
                .satisfies(signup -> assertThat(signup.getDecidedAt()).isNotNull()));
        assertThat(signups.findById(late).orElseThrow().getStatus()).as("came after the page was opened").isEqualTo(SignupStatus.OPEN);
        assertThat(signups.findById(approved).orElseThrow().getStatus()).isEqualTo(SignupStatus.APPROVED);
        assertThat(service.rejectOpen(season.getId(), List.of(first, second), null)).as("a second click").isZero();
        assertThatThrownBy(() -> service.rejectOpen(season.getId(), List.of(late), "r".repeat(501))).isInstanceOf(SignupRejectedException.class);
        assertThatThrownBy(() -> service.rejectOpen(UUID.randomUUID(), List.of(late), null)).isInstanceOf(EntityNotFoundException.class);
        assertThat(signups.findById(late).orElseThrow().getStatus()).isEqualTo(SignupStatus.OPEN);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void givenRejectedSignupsTheOwnerSaw_whenDeletingThemTogether_thenOnlyTheyAndTheirLogosAreGone(CapturedOutput output) {
        // given
        var first = signup(true);
        var second = signup(true);
        var late = signup(true);
        var approved = signup(false);
        var open = signup(true);
        service.approve(approved, form(approved, SignupReviewForm.NEW_TEAM));
        service.rejectOpen(season.getId(), List.of(first, second, late), null);
        var folders = List.of(first, second).stream().map(id -> files.resolve(signups.findById(id).orElseThrow().getLogoUrl()).getParent()).toList();
        var kept = List.of(late, open).stream().map(id -> files.resolve(signups.findById(id).orElseThrow().getLogoUrl())).toList();

        // when
        int deleted = service.deleteRejected(season.getId(), List.of(first, second, approved, open, UUID.randomUUID()));

        // then
        assertThat(deleted).isEqualTo(2);
        assertThat(output).contains("Deleted team signup " + first, "Deleted team signup " + second).doesNotContain("Deleted team signup " + late);
        assertThat(signups.findBySeasonId(season.getId())).extracting(TeamSignup::getId).containsExactlyInAnyOrder(late, approved, open);
        assertThat(folders).allSatisfy(folder -> assertThat(folder).doesNotExist());
        assertThat(kept).allSatisfy(logo -> assertThat(logo).isRegularFile());
        assertThat(service.deleteRejected(season.getId(), List.of(first, second))).as("a second click").isZero();
        assertThatThrownBy(() -> service.deleteRejected(UUID.randomUUID(), List.of(late))).isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    void givenNewerOpenSignupOfTheSameTeam_whenReopeningTheRejectedOne_thenItStaysRejected() {
        // given
        var rejected = signup(false);
        service.reject(rejected, null);
        signup(false);

        // when / then
        assertThatThrownBy(() -> service.reopen(rejected)).isInstanceOf(BusinessRuleException.class)
                .hasMessage("A team with this name has already signed up.");
        assertThat(signups.findById(rejected).orElseThrow().getStatus()).isEqualTo(SignupStatus.REJECTED);
    }

    @Test
    void givenParentAndSubTeamWithTheSameShortName_whenLookingForMatches_thenBothAreOfferedParentFirst() {
        // given
        var parent = helper.createTeam("Test Parent " + suffix, shortName.toLowerCase());
        var sub = helper.createSubTeam("Test Sub " + suffix, shortName, parent);
        var sameName = helper.createTeam(name.toUpperCase(), "X" + suffix);
        helper.createTeam("Test Other " + suffix, "Y" + suffix);

        // when
        var matches = service.teamOptions(name, shortName).matches();

        // then
        assertThat(matches).extracting(SignupTeamOptions.Option::id).containsExactlyInAnyOrder(parent.getId(), sub.getId(), sameName.getId())
                .containsSubsequence(parent.getId(), sub.getId());
    }

    @Test
    void givenParentOrSubTeamWithAPlace_whenApprovingTheOther_thenItIsRefusedAndNamesBoth() {
        for (boolean parentFirst : List.of(true, false)) {
            // given
            var parent = helper.createTeam("Test Parent " + parentFirst + suffix, "P" + suffix);
            var sub = helper.createSubTeam("Test Sub " + parentFirst + suffix, "S" + suffix, parent);
            var first = parentFirst ? parent : sub;
            var second = parentFirst ? sub : parent;
            var approved = signup(false);
            service.approve(approved, form(approved, first.getId().toString()));
            var id = signup(false);
            var form = form(id, second.getId().toString());

            // when / then
            assertThatThrownBy(() -> service.approve(id, form)).as("parent first: %s", parentFirst).isInstanceOf(BusinessRuleException.class)
                    .hasMessageContaining(second.getShortName() + " cannot get a place in")
                    .hasMessageContaining((parentFirst ? "main team " : "sub-team ") + first.getShortName() + " already takes part");
            assertThat(phaseTeams()).contains(first.getId()).doesNotContain(second.getId());
        }
    }

    @Test
    void givenTeamReplacedInTheSeason_whenApprovingASignupAsThatTeam_thenItIsRefused() {
        // given
        var known = knownTeam();
        var successor = helper.createTeam("Test Successor " + suffix, "N" + suffix);
        seasonService.addTeamToSeason(season.getId(), known.getId());
        seasonService.replaceTeam(season.getId(), known.getId(), successor.getId(), LocalDate.of(2091, 3, 1));
        var id = signup(false);

        // when / then
        assertThatThrownBy(() -> service.approve(id, form(id, known.getId().toString()))).isInstanceOfSatisfying(SignupRejectedException.class,
                refused -> assertThat(refused.getField()).isEqualTo("teamChoice"))
                .hasMessage("K" + suffix + " was replaced by N" + suffix + " in this season.");
        assertThat(signups.findById(id).orElseThrow().getStatus()).isEqualTo(SignupStatus.OPEN);
        assertThat(phaseTeams()).containsExactly(successor.getId());
    }

    @Test
    void givenSuccessorThatWasReplacedToo_whenApprovingASignupAsTheFirstTeam_thenTheActiveTeamIsNamed() {
        // given
        var first = knownTeam();
        var second = helper.createTeam("Test Second " + suffix, "M" + suffix);
        var active = helper.createTeam("Test Active " + suffix, "N" + suffix);
        seasonService.addTeamToSeason(season.getId(), first.getId());
        seasonService.replaceTeam(season.getId(), first.getId(), second.getId(), LocalDate.of(2091, 3, 1));
        seasonService.replaceTeam(season.getId(), second.getId(), active.getId(), LocalDate.of(2091, 4, 1));
        var id = signup(false);

        // when / then
        assertThatThrownBy(() -> service.approve(id, form(id, first.getId().toString())))
                .hasMessage("K" + suffix + " was replaced by N" + suffix + " in this season.");
    }

    @Test
    void givenMatchTheOwnerWasNotShown_whenApprovingAsNewTeam_thenItIsRefusedUntilItWasShown() {
        // given
        var known = knownTeam();
        var id = signup(false);
        var form = form(id, SignupReviewForm.NEW_TEAM);
        form.setName("TEST known  " + suffix);

        // when / then
        assertThatThrownBy(() -> service.approve(id, form)).isInstanceOfSatisfying(SignupRejectedException.class,
                refused -> assertThat(refused).returns("teamChoice", SignupRejectedException::getField)
                        .returns(SignupRejectedException.Reason.OVERLOOKED_MATCH, SignupRejectedException::getReason));
        assertThat(teamsOfSeason()).isEmpty();

        // when
        form.setShownMatches(List.of(known.getId()));
        var created = team(service.approve(id, form).getId());

        // then
        assertThat(created.getId()).isNotEqualTo(known.getId());
        assertThat(created.getName()).isEqualTo("TEST known " + suffix);
    }

    @Test
    void givenPeopleBeingSaved_whenApprovingMeanwhile_thenTheApprovalSeesTheNewList() throws Exception {
        // given
        var known = knownTeam();
        seasonService.addTeamToSeason(season.getId(), known.getId());
        var placeId = seasonTeams.findBySeasonIdAndTeamId(season.getId(), known.getId()).orElseThrow().getId();
        var id = signup(false);
        var form = form(id, known.getId().toString());

        // when
        var failure = ConcurrentAttempts.second(tx, () -> {
            seasonService.savePeople(placeId, List.of(new PersonInput(null, TeamRole.MANAGER, "Test Manager", null)));
            return true;
        }, () -> service.approve(id, form));

        // then
        assertThat(failure).isNull();
        assertThat(people(placeId)).containsExactly(tuple(TeamRole.MANAGER, "Test Manager", USER_ID), tuple(TeamRole.STEWARD, "Test Steward", null));
    }

    @Test
    void givenDecisions_whenCounting_thenOnlyOpenSignupsCount() {
        // given
        long before = service.openCount();
        var id = signup(false);
        var approved = signup(false);

        // when / then
        assertThat(service.openCount()).isEqualTo(before + 2);
        service.reject(id, null);
        service.approve(approved, form(approved, SignupReviewForm.NEW_TEAM));
        assertThat(service.openCount()).isEqualTo(before);
    }

    @Test
    void givenNamesOfPeople_whenDeciding_thenNoLogLineHoldsThem() {
        // given
        var logger = (Logger) LoggerFactory.getLogger("org.ctc");
        var lines = new ListAppender<ILoggingEvent>();
        lines.start();
        logger.addAppender(lines);
        try {
            var id = signup(false);
            var form = form(id, SignupReviewForm.NEW_TEAM);
            form.getPeople().getFirst().setDiscordUserId("12345");

            // when
            assertThatThrownBy(() -> service.approve(id, form)).message().doesNotContain("Test Manager", "12345");
            service.approve(id, form(id, SignupReviewForm.NEW_TEAM));
            var other = signup(false);
            service.reject(other, "Private reason");
            service.delete(other);

            // then
            assertThat(lines.list).extracting(ILoggingEvent::getFormattedMessage).anyMatch(line -> line.contains(id.toString()))
                    .noneMatch(line -> line.contains("Test Manager") || line.contains("test.manager") || line.contains("Private reason"));
        } finally {
            logger.detachAppender(lines);
        }
    }

    private void refused(UUID id, String field, Consumer<SignupReviewForm> change) {
        var form = form(id, SignupReviewForm.NEW_TEAM);
        change.accept(form);
        assertThatThrownBy(() -> service.approve(id, form)).as(field).isInstanceOfSatisfying(SignupRejectedException.class, refused -> {
            assertThat(refused.getField()).isEqualTo(field);
            assertThat(refused.getMessage()).isNotBlank().doesNotContain("Test Manager", "Private");
        });
    }

    private UUID signup(boolean logo) {
        return tx.execute(status -> {
            var signup = new TeamSignup();
            signup.setSeason(seasons.findById(season.getId()).orElseThrow());
            signup.setName(name);
            signup.setShortName(shortName);
            signup.setPrimaryColor("#112233");
            signup.setAccentColor("#445566");
            signup.setSubmittedAt(Instant.now());
            signup.addPerson(TeamRole.MANAGER, "Test Manager", "test.manager");
            signup.addPerson(TeamRole.STEWARD, "Test Steward", null);
            var saved = signups.saveAndFlush(signup);
            try {
                if (logo) saved.setLogoUrl(files.storeBytes("signups", saved.getId(), "logo.png", TestImages.png(10, 10)));
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
            return saved.getId();
        });
    }

    /** The form as the page shows it, with the first person linked. */
    private SignupReviewForm form(UUID id, String choice) {
        return tx.execute(status -> {
            var form = SignupReviewForm.of(signups.findById(id).orElseThrow(), List.of());
            form.setTeamChoice(choice);
            form.getPeople().getFirst().setDiscordUserId(USER_ID);
            return form;
        });
    }

    private Team knownTeam() {
        var team = helper.createTeam("Test Known " + suffix, "K" + suffix);
        team.setPrimaryColor("#999999");
        team.setLogoUrl("/uploads/teams/known.png");
        return teams.save(team);
    }

    private void assertUnchanged(Team known) {
        assertThat(teams.findById(known.getId()).orElseThrow()).returns(known.getName(), Team::getName).returns(known.getShortName(), Team::getShortName)
                .returns("#999999", Team::getPrimaryColor).returns(null, Team::getAccentColor).returns("/uploads/teams/known.png", Team::getLogoUrl);
    }

    private Team team(UUID seasonTeamId) {
        return tx.execute(status -> teams.findById(seasonTeams.findById(seasonTeamId).orElseThrow().getTeam().getId()).orElseThrow());
    }

    private List<UUID> teamsOfSeason() {
        return tx.execute(status -> seasonTeams.findBySeasonId(season.getId()).stream().map(place -> place.getTeam().getId()).toList());
    }

    private List<UUID> phaseTeams() {
        return jdbc.queryForList("select team_id from phase_teams where phase_id in (select id from season_phases where season_id = ?)", UUID.class, season.getId());
    }

    private List<Tuple> people(UUID seasonTeamId) {
        return tx.execute(status -> seasonTeams.findById(seasonTeamId).orElseThrow().getPeople().stream()
                .map(person -> tuple(person.getRole(), person.getName(), person.getDiscordUserId())).toList());
    }

    private List<Path> storedFiles() throws IOException {
        var stored = new ArrayList<Path>();
        for (var folder : List.of("signups", "teams", "season-teams")) {
            var root = files.resolve("/uploads/" + folder);
            if (!Files.exists(root)) continue;
            try (Stream<Path> paths = Files.walk(root)) {
                paths.filter(Files::isRegularFile).sorted().forEach(stored::add);
            }
        }
        return stored;
    }
}
