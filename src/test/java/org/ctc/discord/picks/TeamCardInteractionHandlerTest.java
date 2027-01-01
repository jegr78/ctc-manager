package org.ctc.discord.picks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.ctc.admin.service.StoredTeamCards;
import org.ctc.domain.service.TeamStatsService;
import org.ctc.domain.stats.StatsChoice;
import org.ctc.domain.stats.StatsLookupException;
import org.ctc.sitegen.SiteProfileLinks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class TeamCardInteractionHandlerTest {
    private static final StoredTeamCards.StoredCard CARD = new StoredTeamCards.StoredCard(UUID.randomUUID(), UUID.randomUUID(), "Test_Alpha",
            UUID.randomUUID(), "Season *5* - 2026", LocalDate.of(2026, 12, 28), new PickGatewayMessage.Image("team-card.png", new byte[]{1}));
    private final Clock clock = Clock.fixed(PickGatewayReplyTest.NOW, ZoneOffset.UTC);
    private final PickGatewayResponse response = mock(PickGatewayResponse.class);
    private final PickGatewayResponse.Continuation continuation = mock(PickGatewayResponse.Continuation.class);
    private final TeamStatsService teams = mock(TeamStatsService.class);
    private final StoredTeamCards cards = mock(StoredTeamCards.class);
    private final SiteProfileLinks links = mock(SiteProfileLinks.class);
    private final TeamCardInteractionHandler handler = new TeamCardInteractionHandler(teams, cards, links,
            new PublicAnswers(new PublicWorkBudget(new PickGatewaySettings()), new PublicReplyLimit(clock)));

    @BeforeEach
    void setUp() {
        // given
        when(response.deferPrivate()).thenReturn(CompletableFuture.completedFuture(continuation));
        when(teams.identify("Test_Alpha")).thenReturn(new TeamStatsService.TeamRef(CARD.teamId(), "Test_Alpha"));
    }

    @Test
    void givenTeamWithCard_whenAsking_thenAnswerWithNameSeasonLinkAndPicture() {
        // given
        when(cards.newest(CARD.teamId())).thenReturn(Optional.of(CARD));
        when(links.team(CARD.teamId(), CARD.seasonId())).thenReturn("https://example.test/team.html");
        // when
        handle(PickGatewayInteraction.Kind.COMMAND, "teamcard", Map.of("name", List.of("Test_Alpha")));
        // then
        var sent = ArgumentCaptor.forClass(PickGatewayMessage.class);
        verify(continuation).replyPrivate(sent.capture());
        assertThat(sent.getValue().embed()).isEqualTo(new PickGatewayMessage.Embed("Test\\_Alpha", "https://example.test/team.html",
                "Season \\*5\\* - 2026", List.of(), "Card of 28 Dec 2026 · Season *5* - 2026"));
        assertThat(sent.getValue().image()).isEqualTo(CARD.image());
        assertThat(sent.getValue().buttons().getFirst().id()).isEqualTo("ctc-teamcard:share:" + CARD.seasonTeamId());
    }

    @Test
    void givenKnownTeamWithoutCard_whenAsking_thenSayThereIsNoneYet() {
        // given
        when(cards.newest(CARD.teamId())).thenReturn(Optional.empty());
        // when
        handle(PickGatewayInteraction.Kind.COMMAND, "teamcard", Map.of("name", List.of("Test_Alpha")));
        // then
        verify(continuation).replyPrivate("No team card yet for Test\\_Alpha.");
    }

    @Test
    void givenSuggestedTeam_whenAsking_thenItsCardNeedsNoPlaceOnARoster() {
        // given
        when(teams.identify(CARD.teamId().toString())).thenThrow(new StatsLookupException("No team found"));
        when(cards.newest(CARD.teamId())).thenReturn(Optional.of(CARD));
        // when
        handle(PickGatewayInteraction.Kind.COMMAND, "teamcard", Map.of("name", List.of(CARD.teamId().toString())));
        // then
        var sent = ArgumentCaptor.forClass(PickGatewayMessage.class);
        verify(continuation).replyPrivate(sent.capture());
        assertThat(sent.getValue().image()).isEqualTo(CARD.image());
    }

    @Test
    void givenUnknownName_whenAsking_thenSayNoTeamFound() {
        // given
        when(teams.identify("nobody")).thenThrow(new StatsLookupException("No team found"));
        // when
        handle(PickGatewayInteraction.Kind.COMMAND, "teamcard", Map.of("name", List.of("nobody")));
        // then
        verify(continuation).replyPrivate("No team found");
    }

    @Test
    void givenShare_whenClicking_thenPostTheCardOfThatSeason() {
        // given
        when(cards.bySeasonTeam(CARD.seasonTeamId())).thenReturn(Optional.of(CARD));
        // when
        handle(PickGatewayInteraction.Kind.BUTTON, TeamCardInteractionHandler.SHARE + CARD.seasonTeamId(), Map.of());
        // then
        var sent = ArgumentCaptor.forClass(PickGatewayMessage.class);
        verify(continuation).postVisible(sent.capture());
        assertThat(sent.getValue().image()).isEqualTo(CARD.image());
        assertThat(sent.getValue().content()).isEqualTo("Shared by Test Member");
        verify(cards, never()).newest(any());
    }

    @Test
    void givenShareForAMissingCard_whenClicking_thenSayItOnlyPrivately() {
        // given
        when(cards.bySeasonTeam(any())).thenReturn(Optional.empty());
        // when
        handle(PickGatewayInteraction.Kind.BUTTON, TeamCardInteractionHandler.SHARE + UUID.randomUUID(), Map.of());
        // then
        verify(continuation).replyPrivate(PublicAnswers.GONE);
        verify(continuation, never()).postVisible(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ctc-teamcard:share:", "ctc-teamcard:share:nope", "ctc-teamcard:other:3f1c"})
    void givenMalformedShareId_whenClicking_thenAnswerPrivatelyWithoutWork(String action) {
        // when
        handle(PickGatewayInteraction.Kind.BUTTON, action, Map.of());
        // then
        verify(response).replyPrivate(PublicAnswers.GONE);
        verify(response, never()).deferPrivate();
    }

    @Test
    void givenAutocomplete_whenTyping_thenOfferTeamsWithACardAndNothingOnFailure() {
        // given
        when(cards.choices("alp")).thenReturn(List.of(new StatsChoice("Test Alpha (T-ALF)", "t1"))).thenThrow(new IllegalStateException("Test failure"));
        // when
        handle(PickGatewayInteraction.Kind.AUTOCOMPLETE, "teamcard", Map.of("name", List.of("alp")));
        handle(PickGatewayInteraction.Kind.AUTOCOMPLETE, "teamcard", Map.of("name", List.of("alp")));
        // then
        verify(response).replyChoices(List.of(new PickGatewayModal.Option("Test Alpha (T-ALF)", "t1")));
        verify(response).replyChoices(List.of());
    }

    private void handle(PickGatewayInteraction.Kind kind, String action, Map<String, List<String>> values) {
        handler.onInteraction(new PickGatewayInteraction("1", "100", "200", "300", kind, action, values, PickGatewayReplyTest.NOW, response,
                null, "name", "Test Member"), new PickGatewayReply(response, clock, PickGatewayReplyTest.NOW, () -> 0, Runnable::run));
    }
}
