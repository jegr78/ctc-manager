package org.ctc.domain.service;

import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.ctc.discord.event.MatchPreviewFieldsChangedEvent;
import org.ctc.discord.event.MatchScheduleFieldsChangedEvent;
import org.ctc.domain.model.Broadcast;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.repository.RaceRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** Changes stream link and streamer of a matchup, also in the Discord posts of the imported matches behind it. */
@Component
@RequiredArgsConstructor
class MatchupBroadcasts {

	private final RaceRepository races;
	private final ApplicationEventPublisher events;

	/** Blank values clear the fields. */
	void change(PlayoffMatchup matchup, String streamLink, String streamer) {
		boolean linkChanged = !Objects.equals(matchup.getStreamLink(), Broadcast.clean(streamLink));
		boolean streamerChanged = !Objects.equals(matchup.getStreamer(), Broadcast.clean(streamer));
		matchup.setStreamLink(Broadcast.clean(streamLink));
		matchup.setStreamer(Broadcast.clean(streamer));
		if (!linkChanged && !streamerChanged) return;
		races.findByPlayoffMatchupId(matchup.getId()).stream().map(Race::getMatch).filter(Objects::nonNull).map(Match::getId).distinct().forEach(imported -> {
			events.publishEvent(new MatchScheduleFieldsChangedEvent(imported));
			if (linkChanged) events.publishEvent(new MatchPreviewFieldsChangedEvent(imported));
		});
	}
}
