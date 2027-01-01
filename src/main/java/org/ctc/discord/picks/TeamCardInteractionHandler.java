package org.ctc.discord.picks;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.StoredTeamCards;
import org.ctc.domain.service.TeamStatsService;
import org.ctc.domain.stats.StatsCandidates;
import org.ctc.domain.stats.StatsLookupException;
import org.ctc.sitegen.SiteProfileLinks;
import org.springframework.stereotype.Component;

/** Entry point of the public /teamcard command: the newest stored card of a team, never a newly rendered one. */
@Slf4j
@Component
@RequiredArgsConstructor
public class TeamCardInteractionHandler implements PickGatewayInteractionHandler {
    static final String SHARE = "ctc-teamcard:share:";
    private final TeamStatsService teams;
    private final StoredTeamCards cards;
    private final SiteProfileLinks links;
    private final PublicAnswers answers;

    @Override
    public void onInteraction(PickGatewayInteraction event, PickGatewayReply reply) {
        switch (event.kind()) {
            case AUTOCOMPLETE -> reply.replyChoices(choices(event.option("name")));
            case BUTTON -> share(event, reply);
            default -> answers.answer(event, reply, () -> answer(card(event.option("name"))));
        }
    }

    private StoredTeamCards.StoredCard card(String name) {
        return Optional.ofNullable(StatsCandidates.uuid(name)).flatMap(cards::newest).orElseGet(() -> {
            var team = teams.identify(name);
            return cards.newest(team.id()).orElseThrow(() -> new StatsLookupException("No team card yet for " + team.name() + "."));
        });
    }

    private void share(PickGatewayInteraction event, PickGatewayReply reply) {
        UUID seasonTeam = event.action().startsWith(SHARE) ? StatsCandidates.uuid(event.action().substring(SHARE.length())) : null;
        if (seasonTeam == null) {
            reply.replyPrivate(PublicAnswers.GONE);
            return;
        }
        answers.share(event, reply, () -> answer(cards.bySeasonTeam(seasonTeam).orElseThrow(() -> new StatsLookupException(PublicAnswers.GONE))));
    }

    private PublicAnswers.Answer answer(StoredTeamCards.StoredCard card) {
        var embed = new PickGatewayMessage.Embed(PickInteractionViews.escape(card.teamName()), links.team(card.teamId(), card.seasonId()),
                PickInteractionViews.escape(card.seasonTitle()), List.of(), null);
        return new PublicAnswers.Answer(StatsEmbeds.withCard(embed, card), card.image(), SHARE + card.seasonTeamId());
    }

    private List<PickGatewayModal.Option> choices(String query) {
        try {
            return cards.choices(query).stream().map(choice -> new PickGatewayModal.Option(choice.label(), choice.value())).toList();
        } catch (RuntimeException failure) {
            log.warn("Team card autocomplete failed: {}", failure.getClass().getSimpleName());
            return List.of();
        }
    }
}
