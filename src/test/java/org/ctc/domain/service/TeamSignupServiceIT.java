package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.ctc.TestHelper;
import org.ctc.admin.dto.SignupEntryForm;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.SignupWindow;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.model.TeamSignupPerson;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.SignupRequest.Person;
import org.ctc.testsupport.ConcurrentAttempts;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

/** Commits its data, because the lock and the stored files only show across transactions. */
@CtcDevSpringBootContext
@RecordApplicationEvents
@Tag("integration")
class TeamSignupServiceIT {
    private static final Person MANAGER = new Person(TeamRole.MANAGER, "Test Manager", "test.manager");
    private static final Person STEWARD = new Person(TeamRole.STEWARD, "Test Steward", null);
    private static final List<Person> PEOPLE = List.of(MANAGER, STEWARD);

    @Autowired TeamSignupService service;
    @Autowired TeamSignupRepository signups;
    @Autowired SeasonManagementService seasonService;
    @Autowired SeasonRepository seasons;
    @Autowired FileStorageService files;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    private Season season;

    @BeforeEach
    void openSeason() {
        season = seasonService.save(null, "Test Team Signup " + UUID.randomUUID().toString().substring(0, 8), 2091, 1, "", false);
        window(new SignupWindow(true, Instant.now().plus(Duration.ofDays(1))));
    }

    @AfterEach
    void removeSeason() {
        tx.executeWithoutResult(status -> {
            signups.deleteAll(signups.findBySeasonId(season.getId()));
            signups.flush();
            seasons.findById(season.getId()).ifPresent(helper::deleteSeasonCascade);
        });
    }

    @Test
    void givenCompleteForm_whenSubmitting_thenEverythingIsStoredTrimmedAndInOrder(ApplicationEvents events) {
        // given
        var people = new ArrayList<Person>();
        people.add(new Person(TeamRole.MANAGER, " Test Manager ", "  "));
        people.add(new Person(TeamRole.STEWARD, "Test Manager", " test.steward "));
        IntStream.range(0, 12).forEach(i -> people.add(new Person(TeamRole.BROADCASTER, "Test Caster " + i, null)));
        var before = Instant.now().minusSeconds(1);

        // when
        var id = service.submit(new SignupRequest(" Test Team ", " TST ", "#FFdd00", " ", null, people), null).getId();

        // then
        tx.executeWithoutResult(status -> {
            var stored = signups.findById(id).orElseThrow();
            assertThat(stored.getSeason().getId()).isEqualTo(season.getId());
            assertThat(stored.getStatus()).isEqualTo(SignupStatus.OPEN);
            assertThat(stored.getName()).isEqualTo("Test Team");
            assertThat(stored.getShortName()).isEqualTo("TST");
            assertThat(stored.getPrimaryColor()).isEqualTo("#FFdd00");
            assertThat(stored.getSecondaryColor()).isNull();
            assertThat(stored.getAccentColor()).isNull();
            assertThat(stored.getLogoUrl()).isNull();
            assertThat(stored.getSubmittedAt()).isBetween(before, Instant.now().plusSeconds(1));
            assertThat(stored.getPeople()).hasSize(14);
            assertThat(stored.getPeople().subList(2, 14)).extracting(TeamSignupPerson::getName)
                    .containsExactlyElementsOf(IntStream.range(0, 12).mapToObj(i -> "Test Caster " + i).toList());
            assertThat(stored.getPeople().get(0)).returns("Test Manager", TeamSignupPerson::getName)
                    .returns(TeamRole.MANAGER, TeamSignupPerson::getRole).returns(null, TeamSignupPerson::getDiscordName);
            assertThat(stored.getPeople().get(1).getDiscordName()).isEqualTo("test.steward");
        });
        assertThat(events.stream(TeamSignupReceived.class)).containsExactly(new TeamSignupReceived(id));
    }

    @Test
    void givenTwoHundredPeopleInOneRole_whenSubmitting_thenAllAreStored() {
        // given
        var people = new ArrayList<>(PEOPLE);
        IntStream.range(0, 198).forEach(i -> people.add(new Person(TeamRole.BROADCASTER, "Test Caster " + i, null)));

        // when
        var id = service.submit(form("Team", "T", people), null).getId();

        // then
        assertThat(jdbc.queryForObject("select count(*) from team_signup_people where signup_id = ?", Integer.class, id)).isEqualTo(200);
    }

    @Test
    void givenPeopleWithoutDiscordNames_whenSubmitting_thenTheSignupIsAccepted() {
        // when
        var id = service.submit(form("Team", "T", List.of(new Person(TeamRole.MANAGER, "Test", " "), STEWARD)), null).getId();

        // then
        assertThat(jdbc.queryForObject("select count(*) from team_signup_people where signup_id = ? and discord_name is null", Integer.class, id)).isEqualTo(2);
    }

    @Test
    void givenIncompletePeople_whenSubmitting_thenTheMissingFieldIsNamed() {
        // when / then
        refused(form("Team", "T", List.of(STEWARD)), Reason.INVALID, "manager");
        refused(form("Team", "T", List.of(MANAGER)), Reason.INVALID, "steward");
        refused(form("Team", "T", null), Reason.INVALID, "manager");
        refused(form("Team", "T", List.of(MANAGER, STEWARD, new Person(TeamRole.BROADCASTER, " ", null))), Reason.INVALID, "people[2].name");
        refused(form("Team", "T", List.of(MANAGER, STEWARD, new Person(null, "Test", null))), Reason.INVALID, "people[2].role");
        refused(form("Team", "T", Arrays.asList(MANAGER, STEWARD, null)), Reason.INVALID, "people[2].role");
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenTextsAtAndAboveTheirLimits_whenSubmitting_thenOnlyLongerOnesAreRefusedWithTheirField() {
        // when / then
        refused(form(" ", "T", PEOPLE), Reason.INVALID, "name");
        refused(form("Team", null, PEOPLE), Reason.INVALID, "shortName");
        refused(form("n".repeat(101), "T", PEOPLE), Reason.INVALID, "name");
        refused(form("Team", "s".repeat(11), PEOPLE), Reason.INVALID, "shortName");
        refused(form("Team", "T", List.of(new Person(TeamRole.MANAGER, "p".repeat(65), "d"), STEWARD)), Reason.INVALID, "people[0].name");
        refused(form("Team", "T", List.of(MANAGER, new Person(TeamRole.STEWARD, "p", "d".repeat(65)))), Reason.INVALID, "people[1].discordName");
        var longest = List.of(new Person(TeamRole.MANAGER, "p".repeat(64), "d".repeat(64)), STEWARD);
        assertThat(service.submit(form("n".repeat(100), "s".repeat(10), longest), null).getId()).isNotNull();
    }

    @Test
    void givenNamesWithInvisibleOrMissingCharacters_whenSubmitting_thenTheirFieldIsNamed() {
        // when / then
        for (var name : List.of("\u00A0", "\u200B", "\u3164", "Team\nTwo", "Team \u202Eowt", "---")) {
            refused(form(name, "T", PEOPLE), Reason.INVALID, "name");
            refused(form("Team", "T", List.of(MANAGER, new Person(TeamRole.STEWARD, name, null))), Reason.INVALID, "people[1].name");
        }
        refused(form("Team", "T\u200B", PEOPLE), Reason.INVALID, "shortName");
        refused(form("Team", "T", List.of(new Person(TeamRole.MANAGER, "M", "d\nx"), STEWARD)), Reason.INVALID, "people[0].discordName");
    }

    @Test
    void givenDecomposedLettersAndDoubleSpaces_whenSubmitting_thenOneFormIsStoredAndItsVariantsAreDuplicates() {
        // when
        var id = service.submit(form("Team  Mu\u0308ller \uD83C\uDFCE\uFE0F", "MU\u0308L", PEOPLE), null).getId();

        // then
        assertThat(signups.findById(id).orElseThrow().getName()).isEqualTo("Team M\u00FCller \uD83C\uDFCE\uFE0F");
        refused(form("TEAM\u00A0M\u00DCLLER \uD83C\uDFCE\uFE0F", "X", PEOPLE), Reason.DUPLICATE, "name");
        refused(form("Other", "\uFF2D\u00FCl", PEOPLE), Reason.DUPLICATE, "shortName");
        assertThat(service.submit(form("u\u0308".repeat(100), "Y", PEOPLE), null).getName()).as("measured after composing").hasSize(100);
    }

    @Test
    void givenColorThatIsNoSixDigitHexValue_whenSubmitting_thenItsFieldIsNamed() {
        // when / then
        refused(new SignupRequest("Team", "T", "red", null, null, PEOPLE), Reason.INVALID, "primaryColor");
        refused(new SignupRequest("Team", "T", null, "#12345", null, PEOPLE), Reason.INVALID, "secondaryColor");
        refused(new SignupRequest("Team", "T", null, null, "#12345g", PEOPLE), Reason.INVALID, "accentColor");
    }

    @Test
    void givenClosedOrExpiredSeason_whenSubmitting_thenItIsRefusedAsClosed() {
        for (var window : List.of(new SignupWindow(false, null), new SignupWindow(true, Instant.parse("2021-01-31T20:00:00Z")))) {
            // given
            window(window);

            // when / then
            refused(form("Team", "T", PEOPLE), Reason.CLOSED, null);
        }
    }

    @Test
    void givenOpenSignup_whenItsNameOrShortNameComesAgain_thenItIsRefusedUntilTheFirstIsRejected() {
        // given
        var first = service.submit(form("Test Übermut", "TÜB", PEOPLE), null);

        // when / then
        refused(form("test übermut", "X", PEOPLE), Reason.DUPLICATE, "name");
        refused(form("Other", " tüb ", PEOPLE), Reason.DUPLICATE, "shortName");
        assertThat(service.submit(form("TÜB", "Y", PEOPLE), null).getId()).as("a name equal to another short name").isNotNull();

        // when
        jdbc.update("update team_signups set status = 'REJECTED' where id = ?", first.getId());

        // then
        assertThat(service.submit(form("Test Übermut", "TÜB", PEOPLE), null).getId()).isNotNull();
    }

    @Test
    void givenTwoHundredOpenSignups_whenAnotherComes_thenItIsRefusedUntilOneIsDecided() {
        // given
        seedOpenSignups(200);

        // when / then
        refused(form("Team", "T", PEOPLE), Reason.FULL, null);

        // when
        jdbc.update("update team_signups set status = 'REJECTED' where season_id = ? and name = 'Seed 0'", season.getId());

        // then
        assertThat(service.submit(form("Team", "T", PEOPLE), null).getId()).isNotNull();
    }

    @Test
    void givenClosedAndFullSeason_whenAnAdminEntersASignup_thenItIsStoredWithItsDateAndNobodyIsNotified(ApplicationEvents events) {
        // given
        window(new SignupWindow(false, null));
        seedOpenSignups(200);
        var form = entry(" Test  Entered ", "ENT");
        form.setSubmittedAt(LocalDateTime.of(2026, 11, 3, 18, 45));
        form.setLogo("data:image/webp;base64," + Base64.getEncoder().encodeToString(TestImages.fixture("opaque.webp")));
        form.offerMissingRoles();
        form.getPeople().get(1).setName("To be confirmed");
        form.getPeople().get(2).setName("Test Caster");
        form.getPeople().get(2).setDiscordUserId("123456789012345678");

        // when
        var id = service.enter(form).getId();

        // then
        tx.executeWithoutResult(status -> {
            var stored = signups.findById(id).orElseThrow();
            assertThat(stored).returns("Test Entered", TeamSignup::getName).returns("ENT", TeamSignup::getShortName)
                    .returns(SignupStatus.OPEN, TeamSignup::getStatus).returns(Instant.parse("2026-11-03T18:45:00Z"), TeamSignup::getSubmittedAt);
            assertThat(stored.getSeason().getId()).isEqualTo(season.getId());
            assertThat(files.exists(stored.getLogoUrl())).isTrue();
            assertThat(stored.getPeople()).extracting(TeamSignupPerson::getName, TeamSignupPerson::getDiscordName, TeamSignupPerson::getDiscordUserId)
                    .containsExactly(tuple("To be confirmed", null, null), tuple("Test Caster", null, "123456789012345678"));
        });
        assertThat(events.stream(TeamSignupReceived.class)).isEmpty();
    }

    @Test
    void givenOpenSignup_whenAnAdminEntersItsNameOrShortName_thenTheFieldIsNamed() {
        // given
        service.submit(form("Test Team", "TST", PEOPLE), null);

        // when / then
        refusedEntry("name", entry("TEST TEAM", "X"));
        refusedEntry("shortName", entry("Other", "tst"));
        assertThat(service.enter(entry("Other", "X")).getPeople()).as("a team without people").isEmpty();
    }

    @Test
    void givenSameTeamFromTheWebsiteAndAnAdminAtTheSameTime_whenStoring_thenOnlyTheFirstStays() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.enter(entry("Test Twin", "TW")),
                () -> service.submit(form("TEST TWIN", "TW2", PEOPLE), null));

        // then
        assertThat(failure).isInstanceOfSatisfying(SignupRejectedException.class,
                rejected -> assertThat(rejected.getReason()).isEqualTo(Reason.DUPLICATE));
        assertThat(signups.findBySeasonId(season.getId())).hasSize(1);
    }

    @Test
    void givenSignupFromTheWebsiteBeingStored_whenAnAdminEntersTheSameTeam_thenTheEntryIsRefused() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.submit(form("Test Twin", "TW", PEOPLE), null),
                () -> service.enter(entry("TEST TWIN", "TW2")));

        // then
        assertThat(failure).isInstanceOfSatisfying(SignupRejectedException.class, rejected -> assertThat(rejected.getField()).isEqualTo("name"));
        assertThat(signups.findBySeasonId(season.getId())).hasSize(1);
    }

    private SignupEntryForm entry(String name, String shortName) {
        var form = SignupEntryForm.of(season.getId(), Instant.now());
        form.setName(name);
        form.setShortName(shortName);
        return form;
    }

    private void refusedEntry(String field, SignupEntryForm form) {
        assertThatThrownBy(() -> service.enter(form)).isInstanceOfSatisfying(SignupRejectedException.class, rejected -> {
            assertThat(rejected.getReason()).isEqualTo(Reason.DUPLICATE);
            assertThat(rejected.getField()).isEqualTo(field);
        });
    }

    @Test
    void givenSameTeamTwiceAtTheSameTime_whenSubmitting_thenOnlyTheFirstIsStored() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.submit(form("Test Twin", "TW", PEOPLE), null),
                () -> service.submit(form("TEST TWIN", "TW2", PEOPLE), null));

        // then
        assertThat(failure).isInstanceOfSatisfying(SignupRejectedException.class,
                rejected -> assertThat(rejected.getReason()).isEqualTo(Reason.DUPLICATE));
        assertThat(signups.findBySeasonId(season.getId())).hasSize(1);
    }

    @Test
    void givenOnePlaceLeft_whenTwoTeamsSubmitAtTheSameTime_thenOnlyTheFirstIsStored() throws Exception {
        // given
        seedOpenSignups(199);

        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.submit(form("Test One", "ONE", PEOPLE), null),
                () -> service.submit(form("Test Two", "TWO", PEOPLE), null));

        // then
        assertThat(failure).isInstanceOfSatisfying(SignupRejectedException.class,
                rejected -> assertThat(rejected.getReason()).isEqualTo(Reason.FULL));
        assertThat(signups.findBySeasonId(season.getId())).hasSize(200);
    }

    @Test
    void givenSeasonBeingClosed_whenSubmittingMeanwhile_thenItIsRefusedAsClosed() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> window(new SignupWindow(false, null)),
                () -> service.submit(form("Team", "T", PEOPLE), null));

        // then
        assertThat(failure).isInstanceOfSatisfying(SignupRejectedException.class,
                rejected -> assertThat(rejected.getReason()).isEqualTo(Reason.CLOSED));
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenWebpLogo_whenSubmitting_thenANewPngIsStoredInTheFolderOfTheSignup() throws Exception {
        // when
        var id = service.submit(form("Team", "T", PEOPLE), TestImages.fixture("alpha.webp")).getId();

        // then
        var logo = signups.findById(id).orElseThrow().getLogoUrl();
        assertThat(logo).startsWith("/uploads/signups/" + id + "/").endsWith(".png");
        byte[] stored = Files.readAllBytes(files.resolve(logo));
        assertThat(ImageContent.detect(stored)).isEqualTo(ImageContent.Format.PNG);
        assertThat(ImageContent.dimensions(stored)).isEqualTo(new ImageContent.Dimensions(64, 48));
    }

    @Test
    void givenDisguisedDamagedOrOversizedLogo_whenSubmitting_thenItIsRefusedAndNothingIsStored() throws Exception {
        // given
        var before = storedLogos();
        byte[] webp = TestImages.fixture("opaque.webp");

        // when / then
        for (byte[] logo : List.of("<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes(), "GIF89a".getBytes(), TestImages.fixture("animated.webp"),
                Arrays.copyOf(webp, webp.length / 2), TestImages.png(4097, 10))) {
            refused(form("Team", "T", PEOPLE), logo, Reason.INVALID, "logo");
        }
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
        assertThat(storedLogos()).isEqualTo(before);
    }

    @Test
    void givenLogo_whenTheTransactionRollsBack_thenNoFileStays() throws Exception {
        // given
        var before = storedLogos();

        // when
        var during = tx.execute(status -> {
            var logo = service.submit(form("Team", "T", PEOPLE), TestImages.fixture("opaque.webp")).getLogoUrl();
            status.setRollbackOnly();
            return files.exists(logo);
        });

        // then
        assertThat(during).as("the file was written").isTrue();
        assertThat(storedLogos()).isEqualTo(before);
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenRejectedSignupWithLogo_whenItsSeasonIsDeleted_thenItsFolderGoesWithTheCommitOnly() {
        // given
        var id = service.submit(form("Team", "T", PEOPLE), TestImages.fixture("opaque.webp")).getId();
        var folder = files.resolve("/uploads/signups/" + id);
        jdbc.update("update team_signups set status = 'REJECTED', decided_at = current_timestamp where id = ?", id);

        // when
        tx.executeWithoutResult(status -> {
            seasonService.delete(season.getId());
            status.setRollbackOnly();
        });

        // then
        assertThat(folder).as("a rollback keeps the logo").isNotEmptyDirectory();

        // when
        seasonService.delete(season.getId());

        // then
        assertThat(signups.existsById(id)).isFalse();
        assertThat(folder).doesNotExist();
    }

    @Test
    void givenSignupBeingStored_whenItsSeasonIsDeletedMeanwhile_thenTheDeletionIsRefusedAndTheLogoStays() throws Exception {
        // when
        var failure = ConcurrentAttempts.second(tx, () -> service.submit(form("Team", "T", PEOPLE), TestImages.fixture("opaque.webp")),
                () -> seasonService.delete(season.getId()));

        // then
        assertThat(failure).isInstanceOf(BusinessRuleException.class).hasMessage("This season has 1 open team signup. Approve or reject it first.");
        assertThat(signups.findBySeasonId(season.getId())).singleElement()
                .satisfies(signup -> assertThat(files.exists(signup.getLogoUrl())).isTrue());
    }

    private void refused(SignupRequest request, Reason reason, String field) {
        refused(request, null, reason, field);
    }

    private void refused(SignupRequest request, byte[] logo, Reason reason, String field) {
        assertThatThrownBy(() -> service.submit(request, logo)).as("%s at %s", reason, field)
                .isInstanceOfSatisfying(SignupRejectedException.class, rejected -> {
                    assertThat(rejected.getReason()).isEqualTo(reason);
                    assertThat(rejected.getField()).isEqualTo(field);
                    assertThat(rejected.getMessage()).isNotBlank().doesNotContain("Test Manager", "Test Steward");
                });
    }

    private static SignupRequest form(String name, String shortName, List<Person> people) {
        return new SignupRequest(name, shortName, null, null, null, people);
    }

    private Season window(SignupWindow window) {
        return seasonService.save(season.getId(), season.getName(), 2091, 1, "", false, null, null, null, null, null, window);
    }

    private void seedOpenSignups(int count) {
        var now = Timestamp.from(Instant.now());
        jdbc.batchUpdate("insert into team_signups(id,season_id,name,short_name,submitted_at,created_at,updated_at) values(?,?,?,?,?,?,?)",
                IntStream.range(0, count).mapToObj(i -> new Object[] {UUID.randomUUID(), season.getId(), "Seed " + i, "S" + i, now, now, now}).toList());
    }

    private List<Path> storedLogos() throws IOException {
        var root = files.resolve("/uploads/signups");
        if (!Files.exists(root)) return List.of();
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).sorted().toList();
        }
    }
}
