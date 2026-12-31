package org.ctc.admin.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.picks.PickGatewayMessage;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.StatsSeasonService;
import org.ctc.domain.stats.StatsCandidates;
import org.ctc.domain.stats.StatsChoice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The team cards the admin generated, for the public Discord commands; it reads files and never renders. */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class StoredTeamCards {

	private final StatsSeasonService seasons;
	private final TeamCardService cards;
	private final StatsCandidates candidates = new StatsCandidates();

	public record StoredCard(UUID seasonTeamId, UUID teamId, String teamName, UUID seasonId, String seasonTitle,
	                         LocalDate generatedOn, PickGatewayMessage.Image image) {
	}

	/** The card of the latest counted season that has one for this team. */
	public Optional<StoredCard> newest(UUID teamId) {
		return first(seasons.counted().reversed(), entry -> entry.getTeam().getId().equals(teamId));
	}

	public Optional<StoredCard> inSeason(UUID teamId, UUID seasonId) {
		var season = seasons.counted().stream().filter(row -> row.getId().equals(seasonId)).toList();
		return first(season, entry -> entry.getTeam().getId().equals(teamId));
	}

	public Optional<StoredCard> bySeasonTeam(UUID seasonTeamId) {
		return first(seasons.counted(), entry -> entry.getId().equals(seasonTeamId));
	}

	/** The teams with a stored card, matching the query. */
	public List<StatsChoice> choices(String query) {
		return candidates.choices("cards", this::teamsWithStoredCard, query);
	}

	private List<StatsCandidates.Candidate> teamsWithStoredCard() {
		var teams = new HashMap<UUID, Team>();
		for (var season : seasons.counted()) {
			entries(season).filter(cards::cardExists).map(SeasonTeam::getTeam)
					.forEach(team -> teams.put(team.getId(), team));
		}
		return teams.values().stream().sorted(Comparator.comparing(Team::getName, String.CASE_INSENSITIVE_ORDER).thenComparing(Team::getId))
				.map(StatsCandidates.Candidate::of).toList();
	}

	private Optional<StoredCard> first(List<Season> seasons, Predicate<SeasonTeam> wanted) {
		return seasons.stream().flatMap(StoredTeamCards::entries).filter(wanted)
				.flatMap(entry -> read(entry).stream()).findFirst();
	}

	/** Without replaced teams, whose place and possibly file name belong to the successor. */
	private static Stream<SeasonTeam> entries(Season season) {
		return TeamCardService.teamsWithCard(season).stream().filter(entry -> !entry.isReplaced());
	}

	private Optional<StoredCard> read(SeasonTeam entry) {
		Path file = cards.cardFile(entry);
		try {
			if (!Files.isRegularFile(file) || Files.size(file) > PickGatewayMessage.Image.MAX_BYTES) return Optional.empty();
			byte[] png = Files.readAllBytes(file);
			if (!ImageContent.Format.PNG.matches(png)) return Optional.empty();
			var generatedOn = LocalDate.ofInstant(Files.getLastModifiedTime(file).toInstant(), ZoneId.systemDefault());
			return Optional.of(new StoredCard(entry.getId(), entry.getTeam().getId(), entry.getTeam().getName(), entry.getSeason().getId(),
					entry.getSeason().title(), generatedOn, new PickGatewayMessage.Image("team-card.png", png)));
		} catch (IOException e) {
			log.warn("The stored card of season team {} could not be read: {}", entry.getId(), e.getClass().getSimpleName());
			return Optional.empty();
		}
	}
}
