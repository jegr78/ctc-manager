package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.assertj.core.groups.Tuple;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.SeasonTeamPerson;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamPersonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.testsupport.ConcurrentAttempts;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class SeasonTeamPeopleIT {
    private static final String USER_ID = "123456789012345678";
    private static final String CHANGED = "The people of this team changed after the page was opened. Reload the page and try again.";

    @Autowired SeasonManagementService service;
    @Autowired SeasonRepository seasons;
    @Autowired SeasonTeamRepository seasonTeams;
    @Autowired SeasonTeamPersonRepository people;
    @Autowired TeamRepository teams;
    @Autowired FileStorageService files;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    private final String suffix = UUID.randomUUID().toString().substring(0, 6);
    private final List<UUID> teamIds = new ArrayList<>();
    private Season season;
    private UUID first;
    private UUID second;

    @BeforeEach
    void createTeams() {
        season = service.save(null, "Test People " + suffix, 2091, 1, "", false);
        first = seasonTeam("T-A" + suffix);
        second = seasonTeam("T-B" + suffix);
    }

    @AfterEach
    void removeTeams() {
        tx.executeWithoutResult(status -> {
            jdbc.update("delete from phase_teams where phase_id in (select id from season_phases where season_id = ?)", season.getId());
            seasons.findById(season.getId()).ifPresent(helper::deleteSeasonCascade);
            seasons.flush();
            teams.deleteAllById(teamIds);
        });
    }

    @Test
    void givenPeopleOfTwoTeams_whenChangingRemovingLinkingAndAddingInOne_thenTheListIsReplacedAndTheOtherTeamKeepsIts() {
        // given
        service.savePeople(first, List.of(added(TeamRole.MANAGER, "Test Manager"), added(TeamRole.STEWARD, "Test Steward")));
        service.savePeople(second, List.of(added(TeamRole.MANAGER, "Test Other")));
        var steward = ids(first).get(1);

        // when
        service.savePeople(first, List.of(new PersonInput(null, TeamRole.BROADCASTER, "  Test   Caster ", " "),
                new PersonInput(steward, TeamRole.MANAGER, "Test Changed", " " + USER_ID + " ")));

        // then
        assertThat(stored(first)).containsExactly(tuple(TeamRole.BROADCASTER, "Test Caster", null), tuple(TeamRole.MANAGER, "Test Changed", USER_ID));
        assertThat(ids(first).get(1)).as("a changed person keeps the entry").isEqualTo(steward);
        assertThat(stored(second)).containsExactly(tuple(TeamRole.MANAGER, "Test Other", null));
    }

    @Test
    void givenPeople_whenSavingAnEmptyList_thenNobodyIsLeftWithoutAMinimum() {
        // given
        service.savePeople(first, List.of(added(TeamRole.STEWARD, "Test Steward")));

        // when
        service.savePeople(first, List.of());

        // then
        assertThat(stored(first)).isEmpty();
    }

    @Test
    void givenPersonOfAnotherTeamUnknownOrRepeated_whenSaving_thenNothingChanges() {
        // given
        service.savePeople(first, List.of(added(TeamRole.MANAGER, "Test Manager")));
        service.savePeople(second, List.of(added(TeamRole.MANAGER, "Test Other")));
        var own = new PersonInput(ids(first).getFirst(), TeamRole.STEWARD, "Test Changed", null);

        // when / then
        for (var id : List.of(ids(second).getFirst(), UUID.randomUUID(), own.id())) {
            refused(List.of(own, new PersonInput(id, TeamRole.STEWARD, "Test Taken", null)),
                    "Person 2 is no longer in this team's list. Reload the page and try again.");
        }
        assertThat(stored(first)).containsExactly(tuple(TeamRole.MANAGER, "Test Manager", null));
        assertThat(stored(second)).containsExactly(tuple(TeamRole.MANAGER, "Test Other", null));
    }

    @Test
    void givenInvalidPerson_whenSaving_thenTheMessageCountsTheRowAndHoldsNoName() {
        // given
        var valid = added(TeamRole.MANAGER, "Test Manager");

        // when / then
        refused(List.of(valid, added(null, "Private")), "Choose a role for person 2.");
        refused(Arrays.asList(valid, null), "Choose a role for person 2.");
        refused(List.of(valid, added(TeamRole.STEWARD, " ")), "Name of person 2 is required.");
        refused(List.of(valid, added(TeamRole.STEWARD, "---")), "Name of person 2 must contain a letter or a digit.");
        refused(List.of(valid, added(TeamRole.STEWARD, "p".repeat(65))), "Name of person 2 can have at most 64 characters.");
        refused(List.of(valid, added(TeamRole.STEWARD, "Private\nName")),
                "Name of person 2 contains a line break or an invisible character.");
        for (var userId : List.of("1234567890123456", "123456789012345678901", "private.name", "\u0661".repeat(18))) {
            refused(List.of(valid, new PersonInput(null, TeamRole.STEWARD, "Private", userId)),
                    "Discord user ID of person 2 must have 17 to 20 digits.");
        }
        assertThat(stored(first)).isEmpty();
    }

    @Test
    void givenTwoHundredPeople_whenSavingOneMore_thenItIsRefused() {
        // when
        service.savePeople(first, Collections.nCopies(200, added(TeamRole.BROADCASTER, "Test Caster")));

        // then
        assertThat(stored(first)).hasSize(200);
        refused(Collections.nCopies(201, added(TeamRole.BROADCASTER, "Test Caster")), "A team can have at most 200 people.");
        assertThat(stored(first)).hasSize(200);
    }

    @Test
    void givenUnknownSeasonTeam_whenSaving_thenItIsNotFound() {
        // when / then
        assertThatThrownBy(() -> service.savePeople(UUID.randomUUID(), List.of())).isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    void givenSeasonTeamOfAnotherSeason_whenUpdatingIt_thenItKeepsColorsAndPeople() {
        // given
        service.savePeople(first, List.of(added(TeamRole.MANAGER, "Test Manager")));

        // when / then
        assertThatThrownBy(() -> service.updateSeasonTeam(UUID.randomUUID(), first, "#123456", null, null, List.of(), null, null))
                .isInstanceOf(BusinessRuleException.class).hasMessage("This team belongs to another season.");
        assertThat(seasonTeams.findById(first).orElseThrow().getPrimaryColor()).isNull();
        assertThat(stored(first)).hasSize(1);
    }

    @Test
    void givenNoList_whenUpdatingTheTeam_thenItsPeopleStay() throws Exception {
        // given
        service.savePeople(first, List.of(added(TeamRole.MANAGER, "Test Manager")));

        // when
        service.updateSeasonTeam(season.getId(), first, "#123456", null, null, null, null, null);

        // then
        assertThat(seasonTeams.findById(first).orElseThrow().getPrimaryColor()).isEqualTo("#123456");
        assertThat(stored(first)).hasSize(1);
    }

    @Test
    void givenRefusedPerson_whenUpdatingWithLogoAndColors_thenNeitherIsStored() throws Exception {
        // given
        var logo = new MockMultipartFile("logoOverride", "logo.png", "image/png", TestImages.png(10, 10));

        // when / then
        assertThatThrownBy(() -> service.updateSeasonTeam(season.getId(), first, "#123456", null, null, List.of(added(null, "Test")), List.of(), logo))
                .isInstanceOf(BusinessRuleException.class);
        var unchanged = seasonTeams.findById(first).orElseThrow();
        assertThat(unchanged.getPrimaryColor()).isNull();
        assertThat(unchanged.getLogoUrl()).isNull();
        var folder = files.resolve("/uploads/season-teams/" + first);
        if (Files.exists(folder)) assertThat(folder).isEmptyDirectory();
    }

    @Test
    void givenLogoThatCannotBeStored_whenUpdatingPeopleAndColors_thenNeitherIsStored() throws Exception {
        // given
        service.savePeople(first, List.of(added(TeamRole.MANAGER, "Test Manager")));
        var logo = new MockMultipartFile("logoOverride", "logo.png", "image/png", TestImages.png(10, 10)) {
            @Override
            public void transferTo(java.io.File target) throws IOException {
                throw new IOException("disk full");
            }

            @Override
            public void transferTo(java.nio.file.Path target) throws IOException {
                throw new IOException("disk full");
            }
        };

        // when / then
        assertThatThrownBy(() -> service.updateSeasonTeam(season.getId(), first, "#123456", null, null, List.of(), ids(first), logo))
                .isInstanceOf(IOException.class).hasMessage("disk full");
        assertThat(seasonTeams.findById(first).orElseThrow().getPrimaryColor()).isNull();
        assertThat(stored(first)).containsExactly(tuple(TeamRole.MANAGER, "Test Manager", null));
    }

    @Test
    void givenTwoSavesOfOneTeam_whenTheyOverlap_thenTheSecondIsRefused() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> update(List.of(added(TeamRole.MANAGER, "Test One")), List.of()),
                () -> update(List.of(added(TeamRole.MANAGER, "Test Two")), List.of()));

        // then
        assertThat(failure).isInstanceOf(BusinessRuleException.class).hasMessage(CHANGED);
        assertThat(stored(first)).containsExactly(tuple(TeamRole.MANAGER, "Test One", null));
    }

    @Test
    void givenListShownBeforeItsPeopleChanged_whenSavingIt_thenItIsRefusedUntilTheCurrentPeopleWereShown() throws Exception {
        // given
        service.savePeople(first, List.of(added(TeamRole.MANAGER, "Test Manager")));
        var shown = ids(first);
        var kept = new PersonInput(shown.getFirst(), TeamRole.MANAGER, "Test Manager", null);
        service.savePeople(first, List.of(kept, added(TeamRole.STEWARD, "Test Approved")));

        // when / then
        for (var stale : Arrays.asList(shown, List.<UUID>of(), null)) {
            assertThatThrownBy(() -> update(List.of(kept), stale)).isInstanceOf(BusinessRuleException.class).hasMessage(CHANGED);
        }
        assertThat(stored(first)).hasSize(2);
        assertThat(seasonTeams.findById(first).orElseThrow().getPrimaryColor()).isNull();

        // when
        update(List.of(kept), ids(first).reversed());

        // then
        assertThat(stored(first)).containsExactly(tuple(TeamRole.MANAGER, "Test Manager", null));
    }

    @Test
    void givenPeopleOfTwoTeams_whenOneTeamLeavesTheSeason_thenOnlyItsPeopleGo() {
        // given
        service.savePeople(first, List.of(added(TeamRole.MANAGER, "Test Manager")));
        service.savePeople(second, List.of(added(TeamRole.MANAGER, "Test Other")));
        var own = ids(first).getFirst();
        jdbc.update("delete from phase_teams where team_id = ?", teamIds.getFirst());

        // when
        service.removeTeamFromSeason(season.getId(), teamIds.getFirst());

        // then
        assertThat(seasonTeams.existsById(first)).isFalse();
        assertThat(people.existsById(own)).isFalse();
        assertThat(stored(second)).hasSize(1);
    }

    @Test
    void givenPeopleOfBothTeams_whenReplacingOne_thenTheSuccessorTakesThemOverWithoutDoublesAndCanEditThem() {
        // given
        service.savePeople(first, List.of(new PersonInput(null, TeamRole.MANAGER, "Test Manager", USER_ID), added(TeamRole.STEWARD, "Test Steward"),
                new PersonInput(null, TeamRole.BROADCASTER, "Test Renamed", "223456789012345678")));
        service.savePeople(second, List.of(added(TeamRole.MANAGER, "TEST manager"),
                new PersonInput(null, TeamRole.BROADCASTER, "Test Caster", "223456789012345678")));
        var kept = ids(second);

        // when
        replace();

        // then
        assertThat(stored(first)).as("nobody stays at the replaced team").isEmpty();
        assertThat(stored(second)).containsExactly(tuple(TeamRole.MANAGER, "TEST manager", USER_ID),
                tuple(TeamRole.BROADCASTER, "Test Caster", "223456789012345678"), tuple(TeamRole.STEWARD, "Test Steward", null));
        assertThat(ids(second)).startsWith(kept.toArray(UUID[]::new));

        // when
        service.savePeople(second, List.of(new PersonInput(ids(second).getLast(), TeamRole.MANAGER, "Test Steward", null)));

        // then
        assertThat(stored(second)).containsExactly(tuple(TeamRole.MANAGER, "Test Steward", null));
    }

    @Test
    void givenSuccessorOutsideTheSeason_whenReplacingATeam_thenItJoinsWithThePeopleAndCanEditThem() throws Exception {
        // given
        service.savePeople(first, List.of(new PersonInput(null, TeamRole.MANAGER, "Test Manager", USER_ID), added(TeamRole.STEWARD, "Test Steward")));
        var newcomer = tx.execute(status -> helper.createTeam("Test People New " + suffix, "T-C" + suffix).getId());
        teamIds.add(newcomer);

        // when
        service.replaceTeam(season.getId(), teamIds.getFirst(), newcomer, java.time.LocalDate.of(2091, 3, 1));

        // then
        var place = seasonTeams.findBySeasonIdAndTeamId(season.getId(), newcomer).orElseThrow().getId();
        assertThat(stored(first)).isEmpty();
        assertThat(stored(place)).containsExactly(tuple(TeamRole.MANAGER, "Test Manager", USER_ID), tuple(TeamRole.STEWARD, "Test Steward", null));

        // when
        var shown = ids(place);
        service.updateSeasonTeam(season.getId(), place, null, null, null,
                List.of(new PersonInput(shown.getLast(), TeamRole.MANAGER, "Test Steward", null)), shown, null);

        // then
        assertThat(stored(place)).containsExactly(tuple(TeamRole.MANAGER, "Test Steward", null));
    }

    @Test
    void givenTwoListsWithMoreThanTwoHundredPeople_whenReplacing_thenItIsRefusedAndNothingChanges() {
        // given
        service.savePeople(first, List.of(added(TeamRole.MANAGER, "Test Manager")));
        service.savePeople(second, Collections.nCopies(200, added(TeamRole.BROADCASTER, "Test Caster")));

        // when / then
        assertThatThrownBy(this::replace).isInstanceOf(BusinessRuleException.class)
                .hasMessage("A team can have at most 200 people. Shorten the list on the season page first.");
        assertThat(seasonTeams.findById(first).orElseThrow().isReplaced()).isFalse();
        assertThat(stored(first)).hasSize(1);
        assertThat(stored(second)).hasSize(200);
    }

    @Test
    void givenPeopleBeingSaved_whenReplacingTheTeamMeanwhile_thenTheyMoveToo() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> update(List.of(added(TeamRole.MANAGER, "Test Manager")), List.of()), () -> {
            replace();
            return true;
        });

        // then
        assertThat(failure).isNull();
        assertThat(stored(first)).isEmpty();
        assertThat(stored(second)).containsExactly(tuple(TeamRole.MANAGER, "Test Manager", null));
    }

    @Test
    void givenReplacedTeam_whenSavingItsDialogOpenedBefore_thenItsPeopleAreRefused() {
        // given
        replace();

        // when / then
        assertThatThrownBy(() -> update(List.of(added(TeamRole.MANAGER, "Test Manager")), List.of())).isInstanceOf(BusinessRuleException.class)
                .hasMessage("T-A" + suffix + " was replaced by T-B" + suffix + " in this season. Reload the page and edit the people there.");
        assertThat(stored(first)).isEmpty();
    }

    private void replace() {
        jdbc.update("delete from phase_teams where team_id = ?", teamIds.getLast());
        service.replaceTeam(season.getId(), teamIds.getFirst(), teamIds.getLast(), java.time.LocalDate.of(2091, 3, 1));
    }

    @Test
    void givenPerson_whenPrinted_thenTheNameIsLeftOut() {
        // when / then
        assertThat(added(TeamRole.MANAGER, "Private Name").toString()).contains("MANAGER").doesNotContain("Private");
    }

    private String update(List<PersonInput> list, List<UUID> shown) throws IOException {
        return service.updateSeasonTeam(season.getId(), first, "#123456", null, null, list, shown, null);
    }

    private void refused(List<PersonInput> list, String message) {
        assertThatThrownBy(() -> service.savePeople(first, list)).isInstanceOf(BusinessRuleException.class).hasMessage(message);
    }

    private static PersonInput added(TeamRole role, String name) {
        return new PersonInput(null, role, name, null);
    }

    private List<Tuple> stored(UUID seasonTeamId) {
        return read(seasonTeamId, person -> tuple(person.getRole(), person.getName(), person.getDiscordUserId()));
    }

    private List<UUID> ids(UUID seasonTeamId) {
        return read(seasonTeamId, SeasonTeamPerson::getId);
    }

    private <T> List<T> read(UUID seasonTeamId, java.util.function.Function<SeasonTeamPerson, T> value) {
        return tx.execute(status -> seasonTeams.findById(seasonTeamId).map(SeasonTeam::getPeople).orElseThrow().stream().map(value).toList());
    }

    private UUID seasonTeam(String shortName) {
        var teamId = tx.execute(status -> helper.createTeam("Test People " + shortName, shortName).getId());
        teamIds.add(teamId);
        service.addTeamToSeason(season.getId(), teamId);
        return seasonTeams.findBySeasonIdAndTeamId(season.getId(), teamId).orElseThrow().getId();
    }
}
