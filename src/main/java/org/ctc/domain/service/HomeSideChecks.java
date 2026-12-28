package org.ctc.domain.service;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.MatchdayPick;
import org.ctc.domain.model.PickPayload;
import org.ctc.domain.model.PickState;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.MatchdayPickRevisionRepository;
import org.ctc.domain.repository.PickPublicationAttemptRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveEntryService.StoredLive;
import org.ctc.live.LiveTelemetryMemory;
import org.ctc.live.LiveTelemetryMemory.Telemetry;
import org.springframework.stereotype.Service;

/** What keeps races from turning: running work, or a car or track that the new home team cannot use. */
@Service
@RequiredArgsConstructor
public class HomeSideChecks {

	/** A race counts as live this long after its last live position. */
	private static final Duration LIVE = Duration.ofHours(1);
	private static final String AT_HOME = "%1$s cannot be at home in %2$s with %3$s: %4$s";
	private static final String PICKED = "The pick of %1$s for %2$s holds %3$s again once %1$s is at home: %4$s";

	private final PickPublicationAttemptRepository publications;
	private final MatchdayPickRepository picks;
	private final MatchdayPickRevisionRepository revisions;
	private final CarRepository cars;
	private final TrackRepository tracks;
	private final RaceCarSelectionService carSelections;
	private final RaceTrackSelectionService trackSelections;
	private final LiveEntryService liveEntries;
	private final LiveTelemetryMemory telemetry;
	private final Clock clock;

	/** An unconfirmed settings post or live scoring of the race. */
	public Optional<String> running(Race race) {
		return publications.findByActiveRaceId(race.getId())
				.map(attempt -> "A Discord post with the settings of %s is not confirmed yet. Resolve it under Unconfirmed publications first".formatted(name(race)))
				.or(() -> live(race));
	}

	/**
	 * Why the away teams of these races cannot all be at home, with the team, the race and the car or track. An unapproved
	 * pick of an away team counts, because it reserves its choice again. The caller holds the season lock.
	 */
	public Optional<String> conflict(Season season, List<Race> races) {
		var ordered = TieBreakRule.ordered(races);
		var stored = ordered.stream().map(HomeSideChecks::stored).toList();
		return rejection(season, stored).or(() -> {
			var returning = new ArrayList<Choice>();
			for (int i = 0; i < ordered.size(); i++) returning.add(returningPick(ordered.get(i)).orElse(stored.get(i)));
			return returning.equals(stored) ? Optional.empty() : rejection(season, returning);
		});
	}

	public static String name(Race race) {
		var label = RaceNumbering.label(race);
		return label == null ? "the race" : label;
	}

	private Optional<String> live(Race race) {
		if (!race.getResults().isEmpty()) return Optional.empty();
		var since = clock.instant().minus(LIVE);
		return Stream.of(liveEntries.stored(race.getId()).map(StoredLive::updatedAt), telemetry.snapshot(race.getId()).map(Telemetry::at))
				.flatMap(Optional::stream).filter(since::isBefore).findFirst()
				.map(at -> "Live scoring of %s is running. Save its results first".formatted(name(race)));
	}

	/** Adds one race after the other, so that the first rejection belongs to the race added last. */
	private Optional<String> rejection(Season season, List<Choice> choices) {
		for (int last = 0; last < choices.size(); last++) {
			int added = last;
			var choice = choices.get(last);
			var car = carSelections.validateAssignments(season.getId(), IntStream.range(0, choices.size())
					.mapToObj(i -> choices.get(i).carAssignment(i <= added)).toList());
			if (!car.valid()) return Optional.of(choice.refusal(choice.car().getDisplayName(), car.message()));
			var track = trackSelections.rejection(season, IntStream.range(0, choices.size())
					.mapToObj(i -> choices.get(i).trackAssignment(i <= added)).toList());
			if (track != null) return Optional.of(choice.refusal(choice.track().getName(), track));
		}
		return Optional.empty();
	}

	private static Choice stored(Race race) {
		var entry = race.getCarPoolEntry() == null ? null : race.getCarPoolEntry().getId();
		return new Choice(race, entry, race.getCar(), race.getTrack(), AT_HOME);
	}

	private Optional<Choice> returningPick(Race race) {
		return picks.findByRaceId(race.getId()).filter(pick -> isPending(pick) && pick.isOfAwayTeam(race))
				.flatMap(pick -> revisions.findByPickIdAndRevisionNumber(pick.getId(), pick.getLatestRevisionNumber()))
				.map(revision -> picked(race, revision.getPayload()));
	}

	/** A submitted pick that nobody approved reserves its choice. */
	public static boolean isPending(MatchdayPick pick) {
		return pick.getState() != PickState.APPROVED && pick.getLatestRevisionNumber() != null;
	}

	private Choice picked(Race race, PickPayload payload) {
		return new Choice(race, payload.carPoolEntryId(), cars.findById(payload.carId()).orElseThrow(),
				tracks.findById(payload.trackId()).orElseThrow(), PICKED);
	}

	private record Choice(Race race, UUID entryId, Car car, Track track, String text) {

		RaceCarSelectionService.Assignment carAssignment(boolean counts) {
			return new RaceCarSelectionService.Assignment(race.getId(), race.getAwayTeam().getId(), false,
					counts ? entryId : null, counts && car != null ? car.getId() : null, raced() ? car : null);
		}

		RaceTrackSelectionService.Assignment trackAssignment(boolean counts) {
			return new RaceTrackSelectionService.Assignment(race.getId(), race.getAwayTeam(), counts ? track : null, raced());
		}

		String refusal(String item, String reason) {
			return text.formatted(race.getAwayTeam().getShortName(), name(race), item, reason);
		}

		private boolean raced() {
			return !race.getResults().isEmpty();
		}
	}
}
