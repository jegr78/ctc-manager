package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.ctc.admin.dto.SignupEntryForm;
import org.ctc.admin.dto.SignupReviewForm;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.SignupRequest.Person;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

class TeamSignupServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2027, 3, 1, 12, 34, 56);

    private static final SignupRequest REQUEST = new SignupRequest("Test Team", "TST", null, null, null,
            List.of(new Person(TeamRole.MANAGER, "Private Name", "private.discord"), new Person(TeamRole.STEWARD, "Private Name", null)));

    private final SeasonRepository seasons = mock(SeasonRepository.class);
    private final TeamSignupRepository signups = mock(TeamSignupRepository.class);
    private final SignupLogoConverter logos = mock(SignupLogoConverter.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final ImportLockService imports = new ImportLockService();
    private final TeamSignupService service = new TeamSignupService(seasons, signups, logos, mock(FileStorageService.class),
            mock(ApplicationEventPublisher.class), Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC), transactions, imports);

    private final Season season = new Season("Test");

    @BeforeEach
    void openSeason() {
        season.setId(UUID.randomUUID());
        season.setSignupOpen(true);
        when(seasons.findBySignupOpenTrue()).thenReturn(List.of(season));
    }

    static Stream<Arguments> waitingSignups() {
        return Stream.of(
                Arguments.of(Reason.DUPLICATE, "name", List.of(signup("TEST team", "OTHER"))),
                Arguments.of(Reason.DUPLICATE, "shortName", List.of(signup("Other", "tst"))),
                Arguments.of(Reason.FULL, null, IntStream.range(0, 200).mapToObj(i -> signup("Seed " + i, "S" + i)).toList()));
    }

    @ParameterizedTest
    @MethodSource("waitingSignups")
    void givenDuplicateOrFullSeason_whenSubmittingWithLogo_thenItIsRefusedWithoutConversionOrLock(Reason reason, String field, List<TeamSignup> open) {
        // given
        when(signups.findBySeasonIdAndStatus(season.getId(), SignupStatus.OPEN)).thenReturn(open);

        // when / then
        assertThatThrownBy(() -> service.submit(REQUEST, new byte[1])).isInstanceOfSatisfying(SignupRejectedException.class, rejected -> {
            assertThat(rejected.getReason()).isEqualTo(reason);
            assertThat(rejected.getField()).isEqualTo(field);
        });
        verifyNoInteractions(logos, transactions);
    }

    @Test
    void givenRefusedLogo_whenSubmitting_thenNoTransactionStarts() {
        // given
        var refused = new SignupRejectedException(Reason.INVALID, "logo", "damaged");
        when(logos.convert(any())).thenThrow(refused);

        // when / then
        assertThatThrownBy(() -> service.submit(REQUEST, new byte[1])).isSameAs(refused);
        verifyNoInteractions(transactions);
    }

    @Test
    void givenSignupToCheckOnly_whenChecking_thenItIsRefusedLikeARealOneAndNeverStored() {
        // given
        var spaced = new SignupRequest(" Test   Team ", "TST", null, null, null, REQUEST.people());
        var endless = new SignupRequest("n".repeat(101), "TST", null, null, null, REQUEST.people());

        // when / then
        assertThat(service.check(spaced)).isEqualTo("Test Team");
        assertThatThrownBy(() -> service.check(endless)).isInstanceOfSatisfying(SignupRejectedException.class,
                rejected -> assertThat(rejected.getField()).isEqualTo("name"));
        season.setSignupOpen(false);
        assertThatThrownBy(() -> service.check(endless)).as("the season is checked first").isInstanceOfSatisfying(SignupRejectedException.class,
                rejected -> assertThat(rejected.getReason()).isEqualTo(Reason.CLOSED));
        verifyNoInteractions(signups, logos, transactions);
    }

    @Test
    void givenBackupImport_whenSubmitting_thenItIsBusyWithoutReadingTheDatabase() {
        // given
        assertThat(imports.tryLock()).isTrue();

        // when / then
        assertBusy();
        assertThatThrownBy(service::openSeason).isInstanceOf(SignupRejectedException.class);
        verifyNoInteractions(seasons, logos, transactions);
    }

    @Test
    void givenImportThatStartsDuringTheConversion_whenSubmitting_thenItNeverWaitsForItAndNothingIsStored() throws Exception {
        // given
        when(logos.convert(any())).thenAnswer(conversion -> {
            assertThat(imports.tryLock()).isTrue();
            imports.awaitWritersDrained();
            return new byte[1];
        });

        // when / then
        assertBusy();
        verifyNoInteractions(transactions);
    }

    @Test
    void givenFailedTransaction_whenSubmitting_thenTheNextImportNeedNotWait() throws Exception {
        // given
        when(logos.convert(any())).thenReturn(new byte[1]);
        when(transactions.getTransaction(any())).thenThrow(new IllegalStateException("no database"));

        // when
        assertThatThrownBy(() -> service.submit(REQUEST, new byte[1])).isInstanceOf(IllegalStateException.class);

        // then
        assertThat(imports.tryLock()).isTrue();
        imports.awaitWritersDrained();
    }

    private void assertBusy() {
        assertThatThrownBy(() -> service.submit(REQUEST, new byte[1])).isInstanceOfSatisfying(SignupRejectedException.class,
                rejected -> assertThat(rejected.getReason()).isEqualTo(Reason.BUSY));
    }

    @Test
    void givenListWithGaps_whenBuildingARequest_thenItIsCopied() {
        // given
        var people = new ArrayList<Person>();
        people.add(null);

        // when
        var request = new SignupRequest("Team", "T", null, null, null, people);
        people.clear();

        // then
        assertThat(request.people()).hasSize(1).doesNotContainNull().isUnmodifiable();
        assertThat(new SignupRequest("Team", "T", null, null, null, null).people()).isEmpty();
    }

    @Test
    void givenMoreThanTwoHundredPeople_whenSubmitting_thenItIsRefusedBeforeEveryOtherCheck() {
        // given
        var request = new SignupRequest(null, null, "red", null, null, Collections.nCopies(201, null));

        // when / then
        assertThatThrownBy(() -> service.submit(request, new byte[1])).isInstanceOfSatisfying(SignupRejectedException.class, rejected -> {
            assertThat(rejected.getReason()).isEqualTo(Reason.INVALID);
            assertThat(rejected.getField()).isEqualTo("people");
            assertThat(rejected).hasMessage("A signup can name at most 200 people.");
        });
        verifyNoInteractions(logos, seasons, signups, transactions);
    }

    static Stream<Arguments> invalidForms() {
        var manager = new Person(TeamRole.MANAGER, "M", "d");
        var steward = new Person(TeamRole.STEWARD, "S", null);
        var both = List.of(manager, steward);
        return Stream.of(
                Arguments.of("name", new SignupRequest("n".repeat(101), "T", null, null, null, both)),
                Arguments.of("shortName", new SignupRequest("Team", "s".repeat(11), null, null, null, both)),
                Arguments.of("shortName", new SignupRequest("Team", "\uFE0F", null, null, null, both)),
                Arguments.of("shortName", new SignupRequest("Team", "---", null, null, null, both)),
                Arguments.of("primaryColor", new SignupRequest("Team", "T", "red", null, null, both)),
                Arguments.of("people[1].name", new SignupRequest("Team", "T", null, null, null, List.of(manager, new Person(TeamRole.STEWARD, "p".repeat(65), null)))),
                Arguments.of("manager", new SignupRequest("Team", "T", null, null, null, List.of(steward))),
                Arguments.of("steward", new SignupRequest("Team", "T", null, null, null, List.of(manager))),
                Arguments.of("discordName", new SignupRequest("Team", "T", null, null, null, List.of(steward, new Person(TeamRole.MANAGER, "M", null)))));
    }

    @ParameterizedTest
    @MethodSource("invalidForms")
    void givenInvalidFormWithLogo_whenSubmitting_thenItIsRefusedWithoutConversionOrDatabase(String field, SignupRequest request) {
        // when / then
        assertThatThrownBy(() -> service.submit(request, new byte[1])).isInstanceOfSatisfying(SignupRejectedException.class,
                rejected -> assertThat(rejected.getField()).isEqualTo(field));
        verifyNoInteractions(logos, seasons, signups, transactions);
    }

    @Test
    void givenIncompleteOrInvalidEntry_whenEntering_thenItsFieldIsNamedWithoutConversionOrLock() {
        // when / then
        refusedEntry("seasonId", "Choose a season.", form -> form.setSeasonId(null));
        refusedEntry("logo", "The logo is larger than 2 MB.", form -> {
            form.setName(" ");
            form.setLogo("data:image/png;base64," + "A".repeat(4 * 1024 * 1024));
        });
        refusedEntry("logo", "The logo file is empty.", form -> form.setLogo("data:image/png;base64,"));
        refusedEntry("name", "Team name is required.", form -> form.setName(" "));
        refusedEntry("shortName", "Short name can have at most 10 characters.", form -> form.setShortName("s".repeat(11)));
        refusedEntry("accentColor", "Enter the color as a hex value such as #ffdd00.", form -> form.setAccentColor("red"));
        refusedEntry("submittedAt", "The date must not be in the future.", form -> form.setSubmittedAt(NOW.plusMinutes(1)));
        refusedEntry("submittedAt", "Enter a date between 2020 and 2099.", form -> form.setSubmittedAt(NOW.withYear(2019)));
        refusedEntry("logo", "The logo could not be read. Choose it again.", form -> form.setLogo("logo.png"));
        refusedEntry("logo", "The logo could not be read. Choose it again.", form -> form.setLogo("data:image/png;base64,!"));
        refusedEntry("people[0].name", "Name is required.", form -> form.setPeople(people(person(null, null, null), person(TeamRole.MANAGER, " ", "d"))));
        refusedEntry("people[1].discordUserId", "Discord user ID of person 2 must have 17 to 20 digits.",
                form -> form.setPeople(people(person(TeamRole.MANAGER, "M", null), person(TeamRole.STEWARD, " ", ""), person(TeamRole.STEWARD, "S", "12"))));
        refusedEntry("people", "A signup can name at most 200 people.",
                form -> form.setPeople(new ArrayList<>(Collections.nCopies(201, person(TeamRole.MANAGER, "M", null)))));
        verifyNoInteractions(logos, seasons, signups, transactions);
    }

    @Test
    void givenLogo_whenEntering_thenItIsConvertedBeforeTheFirstQuery() {
        // given
        var form = entry();
        form.setSeasonId(UUID.randomUUID());
        form.setLogo("data:image/png;base64,AAAA");
        when(logos.convert(any())).thenAnswer(conversion -> {
            verifyNoInteractions(seasons, signups, transactions);
            return new byte[1];
        });

        // when / then
        assertThatThrownBy(() -> service.enter(form)).isInstanceOfSatisfying(SignupRejectedException.class,
                rejected -> assertThat(rejected.getField()).isEqualTo("seasonId")).hasMessage("This season no longer exists. Choose another one.");
        verify(logos).convert(any());
    }

    @Test
    void givenBackupImport_whenEntering_thenItIsBusy() {
        // given
        assertThat(imports.tryLock()).isTrue();

        // when / then
        assertThatThrownBy(() -> service.enter(entry())).isInstanceOfSatisfying(SignupRejectedException.class,
                rejected -> assertThat(rejected.getReason()).isEqualTo(Reason.BUSY));
        verifyNoInteractions(logos, transactions);
    }

    @Test
    void whenOpeningAnEntry_thenItIsForNowInTheChosenSeason() {
        // when
        var form = service.newEntry(season.getId());

        // then
        assertThat(form.getSeasonId()).isEqualTo(season.getId());
        assertThat(form.submittedInstant()).isEqualTo("2027-03-01T12:34:00Z");
    }

    private void refusedEntry(String field, String message, Consumer<SignupEntryForm> change) {
        var form = entry();
        change.accept(form);
        assertThatThrownBy(() -> service.enter(form)).as(field).isInstanceOfSatisfying(SignupRejectedException.class, rejected -> {
            assertThat(rejected.getReason()).isEqualTo(Reason.INVALID);
            assertThat(rejected.getField()).isEqualTo(field);
        }).hasMessage(message);
    }

    private SignupEntryForm entry() {
        var form = SignupEntryForm.of(season.getId(), NOW.toInstant(ZoneOffset.UTC));
        form.setName("Test Team");
        form.setShortName("TST");
        return form;
    }

    private static List<SignupReviewForm.Person> people(SignupReviewForm.Person... people) {
        return new ArrayList<>(List.of(people));
    }

    private static SignupReviewForm.Person person(TeamRole role, String name, String userId) {
        var person = new SignupReviewForm.Person();
        person.setRole(role);
        person.setName(name);
        person.setDiscordUserId(userId);
        return person;
    }

    @Test
    void givenRequest_whenPrinted_thenNoPersonIsNamed() {
        // when / then
        assertThat(REQUEST.toString()).contains("Test Team").doesNotContainIgnoringCase("private");
    }

    private static TeamSignup signup(String name, String shortName) {
        var signup = new TeamSignup();
        signup.setName(name);
        signup.setShortName(shortName);
        return signup;
    }
}
