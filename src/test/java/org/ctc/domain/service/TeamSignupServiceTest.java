package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.TeamRole;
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

    private static final int MEGABYTE = 1024 * 1024;
    private static final SignupRequest REQUEST = new SignupRequest("Test Team", "TST", null, null, null,
            List.of(new Person(TeamRole.MANAGER, "Private Name", "private.discord"), new Person(TeamRole.STEWARD, "Private Name", null)));

    private final SeasonRepository seasons = mock(SeasonRepository.class);
    private final TeamSignupRepository signups = mock(TeamSignupRepository.class);
    private final PngConverter converter = mock(PngConverter.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final TeamSignupService service = new TeamSignupService(seasons, signups, converter, mock(FileStorageService.class),
            mock(ApplicationEventPublisher.class), Clock.systemUTC(), transactions);

    @BeforeEach
    void openSeason() {
        var season = new Season("Test");
        season.setId(UUID.randomUUID());
        season.setSignupOpen(true);
        when(seasons.findBySignupOpenTrue()).thenReturn(List.of(season));
    }

    @Test
    void givenLogoAboveTwoMegabytes_whenSubmitting_thenItIsRefusedWithoutDecoding() {
        // when / then
        refusedLogo(new byte[2 * MEGABYTE + 1], "The logo is larger than 2 MB.");
        verifyNoInteractions(converter);
    }

    @Test
    void givenLogoThatGrowsAboveTenMegabytes_whenSubmitting_thenItIsRefusedBeforeAnyTransaction() {
        // given
        byte[] logo = new byte[2 * MEGABYTE];
        when(converter.reencode(any(), eq(4096))).thenReturn(new byte[10 * MEGABYTE + 1]);

        // when / then
        refusedLogo(logo, "The logo is larger than 10 MB after its conversion to PNG. Upload a smaller image.");
        verify(converter).reencode(logo, 4096);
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
        verifyNoInteractions(converter, seasons, signups, transactions);
    }

    static Stream<Arguments> invalidForms() {
        var manager = new Person(TeamRole.MANAGER, "M", "d");
        var steward = new Person(TeamRole.STEWARD, "S", null);
        var both = List.of(manager, steward);
        return Stream.of(
                Arguments.of("name", new SignupRequest("n".repeat(101), "T", null, null, null, both)),
                Arguments.of("shortName", new SignupRequest("Team", "s".repeat(11), null, null, null, both)),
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
        verifyNoInteractions(converter, seasons, signups, transactions);
    }

    @Test
    void givenRequest_whenPrinted_thenNoPersonIsNamed() {
        // when / then
        assertThat(REQUEST.toString()).contains("Test Team").doesNotContainIgnoringCase("private");
    }

    private void refusedLogo(byte[] logo, String message) {
        assertThatThrownBy(() -> service.submit(REQUEST, logo)).isInstanceOfSatisfying(SignupRejectedException.class, rejected -> {
            assertThat(rejected.getReason()).isEqualTo(Reason.INVALID);
            assertThat(rejected.getField()).isEqualTo("logo");
            assertThat(rejected).hasMessage(message);
        });
        verifyNoInteractions(transactions, signups);
    }
}
