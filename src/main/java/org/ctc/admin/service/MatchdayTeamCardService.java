package org.ctc.admin.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.service.PowerRankingService;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.TeamCardFiles;
import org.springframework.stereotype.Service;

/** Team cards with the rating, points and record a team had before a regular-season matchday, rendered on request. */
@Service
@RequiredArgsConstructor
public class MatchdayTeamCardService {

	private final MatchdayRepository matchdays;
	private final StandingsService standings;
	private final TeamCardService teamCards;
	private final PowerRankingService powerRankings;

	public record Choice(UUID id, String label) {
	}

	public record MatchdayCard(SeasonTeam seasonTeam, Integer rating, int points, String record) {
	}

	public List<Choice> choices(Season season) {
		return regularMatchdays(season).stream()
				.map(matchday -> new Choice(matchday.getId(), "Before " + matchday.getLabelWithGroup()))
				.toList();
	}

	public Matchday find(Season season, UUID matchdayId) {
		return regularMatchdays(season).stream().filter(matchday -> matchday.getId().equals(matchdayId)).findFirst()
				.orElseThrow(() -> new EntityNotFoundException("Matchday", matchdayId));
	}

	public List<MatchdayCard> cards(Season season, Matchday matchday) {
		var table = standings.standingsBefore(matchday, null).stream()
				.collect(Collectors.toMap(standing -> standing.getTeam().getId(), Function.identity()));
		var ratings = powerRankings.ratingsAt(season, matchday, false);
		return TeamCardService.teamsWithCard(season).stream().map(seasonTeam -> {
			var standing = table.get(season.activeTeam(seasonTeam.getTeam()).getId());
			var rating = ratings.get(seasonTeam.getId());
			return standing == null ? new MatchdayCard(seasonTeam, rating, 0, "0 - 0 - 0")
					: new MatchdayCard(seasonTeam, rating, standing.getPoints(), standing.getMatchRecord());
		}).toList();
	}

	public byte[] card(SeasonTeam seasonTeam, UUID matchdayId) throws IOException {
		return teamCards.cardBefore(seasonTeam, find(seasonTeam.getSeason(), matchdayId));
	}

	public byte[] zip(Season season, UUID matchdayId) throws IOException {
		var matchday = find(season, matchdayId);
		var buffer = new ByteArrayOutputStream();
		var written = new HashSet<String>();
		try (var zip = new ZipOutputStream(buffer)) {
			for (var seasonTeam : TeamCardService.teamsWithCard(season)) {
				zip.putNextEntry(new ZipEntry(uniqueName(TeamCardFiles.fileName(seasonTeam), written)));
				zip.write(teamCards.cardBefore(seasonTeam, matchday));
				zip.closeEntry();
			}
		}
		return buffer.toByteArray();
	}

	private static String uniqueName(String team, Set<String> written) {
		String name = team + "-card.png";
		for (int number = 2; !written.add(name); number++) name = team + "-" + number + "-card.png";
		return name;
	}

	private List<Matchday> regularMatchdays(Season season) {
		return matchdays.findBySeasonIdOrderBySortIndexAsc(season.getId()).stream()
				.filter(matchday -> matchday.getPhase().getPhaseType() == PhaseType.REGULAR).toList();
	}
}
