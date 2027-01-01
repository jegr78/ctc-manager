package org.ctc.discord.picks;

import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.StoredTeamCards;
import org.ctc.discord.cards.DriverCardPainter;
import org.ctc.discord.cards.TeamStatsCardPainter;
import org.ctc.discord.picks.PublicAnswers.Answer;
import org.ctc.domain.service.DriverStatsService;
import org.ctc.domain.service.StatsSeasonService;
import org.ctc.domain.service.TeamStatsService;
import org.ctc.domain.stats.StatsChoice;
import org.ctc.domain.stats.StatsLookupException;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.domain.stats.StatsScope;
import org.ctc.sitegen.SiteProfileLinks;
import org.springframework.stereotype.Component;

/**
 * Entry point of the public /stats command. Answers are private embeds with a card and without mentions; the stateless
 * "Share in channel" button recomputes the answer and posts it visibly.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StatsInteractionHandler implements PickGatewayInteractionHandler {
    static final String SHARE = "ctc-stats:share:";
    private final DriverStatsService drivers;
    private final TeamStatsService teams;
    private final StatsSeasonService seasons;
    private final SiteProfileLinks links;
    private final StoredTeamCards cards;
    private final DriverCardPainter painter;
    private final TeamStatsCardPainter teamPainter;
    private final PublicAnswers answers;

    @Override
    public void onInteraction(PickGatewayInteraction event, PickGatewayReply reply) {
        switch (event.kind()) {
            case AUTOCOMPLETE -> reply.replyChoices(choices(event));
            case BUTTON -> share(event, reply);
            default -> {
                boolean driver = "driver".equals(event.subcommand());
                if (!driver && !"team".equals(event.subcommand())) {
                    reply.replyPrivate("Choose /stats driver or /stats team.");
                    return;
                }
                answers.answer(event, reply, () -> compute(driver, event.option("name"), event.option("scope"), event.option("season")));
            }
        }
    }

    private void share(PickGatewayInteraction event, PickGatewayReply reply) {
        var request = ShareRequest.parse(event.action());
        if (request == null) {
            reply.replyPrivate(PublicAnswers.GONE);
            return;
        }
        answers.share(event, reply, () -> {
            if (!(request.driver() ? drivers.exists(request.id()) : teams.exists(request.id()))) throw new StatsLookupException(PublicAnswers.GONE);
            return compute(request.driver(), request.id().toString(), request.scope(), request.season());
        });
    }

    private Answer compute(boolean driver, String name, String scopeOption, String seasonOption) {
        var scope = StatsScope.parse(scopeOption);
        return driver ? driver(name, scope, seasonOption) : team(name, scope, seasonOption);
    }

    private Answer driver(String name, StatsScope scope, String seasonOption) {
        var stats = drivers.stats(name, scope, seasonOption);
        String url = stats.period().alltime() ? links.driverCareer(stats.driverId()) : links.driver(stats.driverId(), stats.profileSeasonId());
        var card = painter.paint(stats).map(png -> new PickGatewayMessage.Image("driver-card.png", png)).orElse(null);
        return new Answer(StatsEmbeds.driver(stats, url), card, ShareRequest.id(true, stats.driverId(), stats.period()));
    }

    private Answer team(String name, StatsScope scope, String seasonOption) {
        var stats = teams.stats(name, scope, seasonOption);
        boolean alltime = stats.period().alltime();
        String url = alltime ? links.teamCareer(stats.teamId()) : links.team(stats.teamId(), stats.profileSeasonId());
        UUID chosen = alltime ? teams.identify(name).id() : stats.teamId();
        var background = alltime ? cards.newestStatsBackground(stats.teamId()) : cards.statsBackground(stats.teamId(), stats.period().season().id());
        var card = background.flatMap(png -> teamPainter.paint(stats, png))
                .map(png -> new PickGatewayMessage.Image("team-stats-card.png", png)).orElse(null);
        return new Answer(StatsEmbeds.team(stats, url), card, ShareRequest.id(false, chosen, stats.period()));
    }

    private List<PickGatewayModal.Option> choices(PickGatewayInteraction event) {
        try {
            List<StatsChoice> found;
            if ("season".equals(event.focused())) {
                found = seasons.choices(event.option("season"));
            } else if ("name".equals(event.focused()) && "driver".equals(event.subcommand())) {
                found = drivers.choices(event.option("name"), scope(event.option("scope")), event.option("season"));
            } else if ("name".equals(event.focused()) && "team".equals(event.subcommand())) {
                found = teams.choices(event.option("name"), scope(event.option("scope")), event.option("season"));
            } else {
                found = List.of();
            }
            return found.stream().map(choice -> new PickGatewayModal.Option(choice.label(), choice.value())).toList();
        } catch (RuntimeException failure) {
            log.warn("Stats autocomplete failed: {}", failure.getClass().getSimpleName());
            return List.of();
        }
    }

    private static StatsScope scope(String option) {
        try {
            return StatsScope.parse(option);
        } catch (StatsLookupException invalid) {
            return StatsScope.ALLTIME;
        }
    }

    /**
     * The share button's custom ID: {@code ctc-stats:share:<d|t>:<entity>:<a|s>:<season or ->}, at most 93 characters. It
     * names the season the answer showed; {@code c} from earlier buttons still parses as the current season.
     */
    record ShareRequest(boolean driver, UUID id, String scope, String season) {
        static String id(boolean driver, UUID entity, StatsPeriod period) {
            String shown = period.alltime() ? "a:-" : "s:" + period.season().id();
            return SHARE + (driver ? "d" : "t") + ":" + entity + ":" + shown;
        }

        static ShareRequest parse(String action) {
            if (action == null || !action.startsWith(SHARE)) return null;
            String[] parts = action.substring(SHARE.length()).split(":", -1);
            if (parts.length != 4 || !List.of("d", "t").contains(parts[0])) return null;
            String scope = switch (parts[2]) { case "c" -> "current"; case "a" -> "alltime"; case "s" -> "season"; default -> null; };
            try {
                UUID entity = UUID.fromString(parts[1]);
                String season = "-".equals(parts[3]) ? null : UUID.fromString(parts[3]).toString();
                if (scope == null || ("season".equals(scope) != (season != null))) return null;
                return new ShareRequest("d".equals(parts[0]), entity, scope, season);
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }
    }
}
