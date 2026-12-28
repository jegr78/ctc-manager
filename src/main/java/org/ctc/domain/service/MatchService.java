package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.MatchForm;
import org.ctc.admin.dto.MatchPreviewPreFlightResult;
import org.ctc.discord.dto.ArchiveCategory;
import org.ctc.discord.event.MatchPreviewFieldsChangedEvent;
import org.ctc.discord.event.MatchScheduleFieldsChangedEvent;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.model.DiscordPost;
import org.ctc.discord.model.DiscordPostType;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.discord.service.DiscordCategoryResolver;
import org.ctc.discord.service.DiscordGlobalConfigService;
import org.ctc.discord.service.DiscordPostService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Broadcast;
import org.ctc.domain.model.LineupTargetRules;
import org.ctc.domain.model.MainTeamRule;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.RacePenaltyRevision;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.PickPublicationAttemptRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static org.springframework.util.StringUtils.hasText;

@Slf4j
@Service
@RequiredArgsConstructor
public class MatchService {
    private final ScoreWriteLockService scoreLocks;
    private final PickWindowService pickWindows;
    private final PickLifecycleGuard pickGuard;
    private final IncidentLifecycleGuard incidentGuard;
    private final RacePenaltyLifecycleGuard penaltyGuard;
    private final RaceDisqualificationLifecycleGuard disqualificationGuard;

	private final MatchRepository matchRepository;
	private final MatchdayRepository matchdayRepository;
	private final TeamRepository teamRepository;
	private final RaceRepository raceRepository;
	private final ScoringService scoringService;
	private final DiscordCategoryResolver discordCategoryResolver;
	private final DiscordPostService discordPostService;
	private final DiscordPostRepository discordPostRepository;
	private final DiscordGlobalConfigService discordGlobalConfigService;
	private final ApplicationEventPublisher eventPublisher;
	private final Clock clock;
	private final SeasonRepository seasonRepository;
	private final RaceLineupRepository raceLineupRepository;
	private final MatchGroupService matchGroups;
	private final PickPublicationAttemptRepository publications;
    private final EntityManager entityManager;

	public Match getMatch(UUID matchId) {
		return matchRepository.findById(matchId)
				.orElseThrow(() -> new EntityNotFoundException("Match", matchId));
	}

	public Match findById(UUID id) {
		return matchRepository.findById(id)
				.orElseThrow(() -> new EntityNotFoundException("Match", id));
	}

	public MatchDetailData getDetailData(UUID id) {
		Match match = findById(id);
		if (match.getDiscordChannelId() == null || match.getDiscordChannelArchivedAt() != null) {
			return new MatchDetailData(match, List.of(), null);
		}
		try {
			int year = LocalDate.now(clock).getYear();
			List<ArchiveCategory> categories = discordCategoryResolver.resolveArchiveCategoriesFor(year);
			String defaultSelectionId = discordCategoryResolver.defaultSelection(categories)
					.map(ArchiveCategory::id)
					.orElse(null);
			return new MatchDetailData(match, categories, defaultSelectionId);
		} catch (DiscordApiException e) {
			log.warn("Failed to resolve archive categories for match {}: {}", id, e.toString());
			return new MatchDetailData(match, List.of(), null);
		}
	}

	public Map<String, Object> buildMatchDetailModel(UUID id) {
		MatchDetailData data = getDetailData(id);
		Match match = data.match();
		String awayShort = match.awayLabel();
		boolean channelLinked = match.getDiscordChannelId() != null;

		Map<String, Object> model = new HashMap<>();
		model.put("match", match);
		var matchup = match.playoffMatchup();
		model.put("playoffMatchup", matchup);
		model.put("streamer", matchup != null ? matchup.getStreamer() : match.getStreamer());
		model.put("streamLink", matchup != null ? matchup.getStreamLink() : match.getStreamLink());
		model.put("legs", TieBreakRule.ordered(match.getRaces()));
		model.put("raceLabels", RaceNumbering.labels(match.getRaces()));
        model.put("raceCarPresentations", RaceCarPresentation.forRaces(match.getRaces()));
		model.put("homeSide", match.hasTwoTeams() ? new HomeSide(match.homeTeamOfFirstRace(),
				match.getRaces().stream().anyMatch(RaceNumbering::isNumbered), false) : null);
		model.put("archiveCategories", data.archiveCategories());
		model.put("defaultSelectionId", data.defaultSelectionId());
		model.put("pageTitle", "Match: " + match.getHomeTeam().getShortName() + " vs " + awayShort);

		model.put("teamCardsPost", findMatchPost(match, DiscordPostType.TEAM_CARDS));
		model.put("settingsPost", findMatchPost(match, DiscordPostType.SETTINGS));
		model.put("lobbySettingsPost", findMatchPost(match, DiscordPostType.LOBBY_SETTINGS));
		model.put("lineupsPost", findMatchPost(match, DiscordPostType.LINEUPS));
		model.put("provisionalPost", findMatchPost(match, DiscordPostType.PROVISIONAL_SCORES));
		model.put("matchHasCompleteSettings",
				channelLinked && discordPostService.matchHasCompleteSettings(match));
		model.put("matchHasCompleteLineups",
				channelLinked && discordPostService.matchHasCompleteLineups(match));
		model.put("matchHasProvisionalData",
				channelLinked && discordPostService.matchHasProvisionalData(match));

		DiscordPost matchResultsPost = findMatchPost(match, DiscordPostType.MATCH_RESULTS);
		model.put("matchResultsPost", matchResultsPost);
		model.put("matchResultsStale", isStale(matchResultsPost, latestRaceResultUpdate(match)));
		model.put("schedulePost", findMatchPost(match, DiscordPostType.SCHEDULE));
		model.put("matchCanRenderResults", discordPostService.matchCanRenderResults(match));
		model.put("scheduleVisible",
				match.getRaces().stream().map(Race::getDateTime).anyMatch(Objects::nonNull));

		DiscordGlobalConfig config = discordGlobalConfigService.getOrInitialize();
		String announcementWebhookUrl = config.getAnnouncementWebhookUrl();
		boolean discordAnnouncementsConfigured = hasText(announcementWebhookUrl);
		DiscordPost matchPreviewPost = discordAnnouncementsConfigured
				? discordPostRepository.findByChannelIdAndPostTypeAndMatchId(
						discordPostService.resolveAnnouncementChannelId(announcementWebhookUrl),
						DiscordPostType.MATCH_PREVIEW, match.getId()).orElse(null)
				: null;
		MatchPreviewPreFlightResult matchPreviewPreFlight = discordPostService.canPostMatchPreview(match);
		model.put("discordAnnouncementsConfigured", discordAnnouncementsConfigured);
		model.put("matchPreviewPost", matchPreviewPost);
		model.put("matchPreviewPreFlight", matchPreviewPreFlight);
		return model;
	}

	private DiscordPost findMatchPost(Match match, DiscordPostType type) {
		if (match.getDiscordChannelId() == null) {
			return null;
		}
		return discordPostRepository
				.findByChannelIdAndPostTypeAndMatchId(match.getDiscordChannelId(), type, match.getId())
				.orElse(null);
	}

	private static boolean isStale(DiscordPost post, LocalDateTime latestRaceResultUpdate) {
		if (post == null || post.getUpdatedAt() == null || latestRaceResultUpdate == null) {
			return false;
		}
		return post.getUpdatedAt().isBefore(latestRaceResultUpdate);
	}

	private static LocalDateTime latestRaceResultUpdate(Match match) {
        return match.getRaces().stream()
                .flatMap(race -> java.util.stream.Stream.concat(
                        race.getResults().stream().map(RaceResult::getUpdatedAt),
                        race.getPenaltyRevisions().stream().map(RacePenaltyRevision::getCreatedAt)))
                .filter(Objects::nonNull).max(LocalDateTime::compareTo).orElse(null);
	}

	/** Whether the link may be saved for the match, see {@link Broadcast#accepts}. */
	@Transactional(readOnly = true)
	public boolean acceptsStreamLink(UUID id, String streamLink) {
		var match = findById(id);
		return match.playoffMatchup() != null || Broadcast.accepts(streamLink, match.getStreamLink());
	}

	@Transactional
	public void updateDiscordFields(UUID id, MatchForm form) {
		Match match = findById(id);
		boolean ownBroadcast = match.playoffMatchup() == null;
		if (ownBroadcast && !Broadcast.accepts(form.getStreamLink(), match.getStreamLink())) {
			throw new BusinessRuleException(Broadcast.rejection(form.getStreamLink()));
		}
		String streamLink = ownBroadcast ? Broadcast.clean(form.getStreamLink()) : match.getStreamLink();
		String streamer = ownBroadcast ? Broadcast.clean(form.getStreamer()) : match.getStreamer();
		boolean broadcastChanged = !Objects.equals(Broadcast.clean(match.getStreamLink()), Broadcast.clean(streamLink));
		boolean streamerChanged = !Objects.equals(Broadcast.clean(match.getStreamer()), Broadcast.clean(streamer));
		String beforeTeaser = match.getDiscordTeaser();
		String beforeLobbyHost = match.getLobbyHost();
		String beforeRaceDirector = match.getRaceDirector();

		match.setDiscordTeaser(form.getDiscordTeaser());
		match.setStreamLink(streamLink);
		match.setLobbyHost(form.getLobbyHost());
		match.setRaceDirector(form.getRaceDirector());
		match.setStreamer(streamer);
		Match saved = matchRepository.save(match);

		boolean scheduleFieldsChanged = !Objects.equals(beforeLobbyHost, form.getLobbyHost())
				|| !Objects.equals(beforeRaceDirector, form.getRaceDirector())
				|| streamerChanged || broadcastChanged;
		if (scheduleFieldsChanged) {
			eventPublisher.publishEvent(new MatchScheduleFieldsChangedEvent(saved.getId()));
		}

		boolean previewFieldsChanged = !Objects.equals(beforeTeaser, form.getDiscordTeaser())
				|| broadcastChanged;
		if (previewFieldsChanged) {
			eventPublisher.publishEvent(new MatchPreviewFieldsChangedEvent(saved.getId()));
		}
	}

	@Transactional
	public void updateMatchEdit(UUID id, MatchForm form) {
		updateWalkover(id, form.getWalkoverTeamId());
		updateDiscordFields(id, form);
	}

	/** True for a quick score, which no driver results back. */
	public boolean isScoreClearable(Match match) {
		return !match.isBye() && match.getWalkoverTeam() == null
				&& (match.getHomeScore() != null || match.getAwayScore() != null) && !hasResults(match);
	}

	/** Makes a quick-scored match unplayed again. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void clearScore(UUID matchId) {
		scoreLocks.lockMatch(matchId);
		var match = findById(matchId);
		if (match.getWalkoverTeam() != null) {
			throw new BusinessRuleException("A walkover match has no score");
		}
		if (hasResults(match)) {
			throw new BusinessRuleException("This score comes from driver results. Change them in the race's results editor");
		}
		match.setHomeScore(null);
		match.setAwayScore(null);
		matchRepository.save(match);
		log.info("Cleared the score of match {}", matchId);
	}

	/** The other matchdays of the match's phase; none for a playoff leg or a Swiss round, whose workspace owns the pairings. */
	@Transactional(readOnly = true)
	public List<Matchday> moveTargets(Match match) {
		var phase = match.getMatchday().getPhase();
		if (phase.isBracket() || phase.getFormat() == SeasonFormat.SWISS) {
			return List.of();
		}
		return matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phase.getId()).stream()
				.filter(matchday -> !matchday.getId().equals(match.getMatchday().getId())).toList();
	}

	/** Moves the match with its legs, lineups and results to another matchday of its phase. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Match moveToMatchday(UUID matchId, UUID matchdayId) {
		scoreLocks.lockMatch(matchId);
		var match = findById(matchId);
		var target = moveTargets(match).stream().filter(matchday -> matchday.getId().equals(matchdayId)).findFirst()
				.orElseThrow(() -> new BusinessRuleException("Choose another matchday of the same phase"));
		var home = match.getHomeTeam();
		var away = match.getAwayTeam();
		var rejection = matchGroups.rejection(target, home, away);
		if (rejection == null && holdsPairing(match, target)) {
			rejection = target.getLabel() + " already has this match";
		}
		var legs = raceRepository.findByMatchId(matchId);
		for (var leg : legs) {
			if (rejection == null && leg.getPlayoffMatchup() != null) rejection = "The races of a playoff matchup keep their matchday";
			if (rejection == null && publications.existsByRaceId(leg.getId())) {
				rejection = "The settings of this match were published for its matchday";
			}
			if (rejection == null) rejection = pickGuard.identityRejection(leg, matchdayId, leg.getHomeTeam(), leg.getAwayTeam());
			if (rejection == null) rejection = incidentGuard.identityRejection(leg, matchdayId, leg.getHomeTeam(), leg.getAwayTeam());
			if (rejection == null) rejection = penaltyGuard.identityRejection(leg, matchdayId, leg.getHomeTeam(), leg.getAwayTeam());
			if (rejection == null) rejection = disqualificationGuard.identityRejection(leg, matchdayId, leg.getHomeTeam(), leg.getAwayTeam());
		}
		if (rejection == null && match.getDiscordChannelId() != null) {
			rejection = "The match has a Discord channel named after its matchday";
		}
		if (rejection != null) {
			throw new BusinessRuleException(rejection);
		}
		requireNoLineupOverlap(legs, target);
		match.setMatchday(target);
		legs.forEach(leg -> leg.setMatchday(target));
		matchRepository.save(match);
		log.info("Moved match {} to matchday {}", matchId, matchdayId);
		return match;
	}

	private boolean holdsPairing(Match match, Matchday target) {
		var home = match.getHomeTeam().getId();
		if (match.isBye()) {
			return matchRepository.existsByMatchdayIdAndHomeTeamIdAndByeTrue(target.getId(), home);
		}
		if (match.getAwayTeam() == null) {
			return matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamIsNullAndByeFalse(target.getId(), home);
		}
		var away = match.getAwayTeam().getId();
		return matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamId(target.getId(), home, away)
				|| matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamId(target.getId(), away, home);
	}

	/** A driver fields for only one team of an organisation per matchday. */
	private void requireNoLineupOverlap(List<Race> legs, Matchday target) {
		var there = raceLineupRepository.findByRaceMatchdayId(target.getId());
		for (var row : raceLineupRepository.findByRaceIdIn(legs.stream().map(Race::getId).toList())) {
			there.stream().filter(other -> other.getDriver().getId().equals(row.getDriver().getId())
							&& !other.getTeam().getId().equals(row.getTeam().getId())
							&& LineupTargetRules.sameOrganisation(other.getTeam(), row.getTeam()))
					.findFirst().ifPresent(other -> {
						throw new BusinessRuleException(row.getDriver().getPsnId() + " already drives for "
								+ other.getTeam().getShortName() + " on " + target.getLabel());
					});
		}
	}

	private boolean hasResults(Match match) {
		return raceRepository.findByMatchId(match.getId()).stream().anyMatch(race -> !race.getResults().isEmpty());
	}

	@Transactional
	public void updateWalkover(UUID matchId, UUID walkoverTeamId) {
		scoreLocks.lockMatch(matchId);
		Match match = findById(matchId);
		if (walkoverTeamId == null) {
            if (match.getWalkoverTeam() == null) return;
			match.setWalkoverTeam(null);
			List<Race> legs = raceRepository.findByMatchId(matchId);
			boolean hasResults = legs.stream().anyMatch(race -> !race.getResults().isEmpty());
			if (hasResults) {
				matchRepository.save(match);
				scoringService.recomputeMatchScoresFromAllLegs(legs.getFirst());
			} else {
				match.setHomeScore(null);
				match.setAwayScore(null);
				matchRepository.save(match);
			}
			log.info("Cleared walkover for match {}", matchId);
			return;
		}
		if (match.isBye()) {
			throw new BusinessRuleException("A bye match cannot be marked as a walkover.");
		}
		if (match.getAwayTeam() == null) {
			throw new BusinessRuleException("Match has no away team — cannot be a walkover.");
		}
		if (!org.ctc.domain.model.MatchWalkoverRules.valid(walkoverTeamId,
                match.getHomeTeam() == null ? null : match.getHomeTeam().getId(), match.getAwayTeam().getId(), match.isBye())) {
			throw new BusinessRuleException("Walkover team must be one of the match's two teams.");
		}
        if (raceRepository.findByMatchId(matchId).stream().anyMatch(race -> race.getPlayoffMatchup() != null))
            throw new BusinessRuleException("Use the playoff matchup to record this walkover; preserve its regular pairing anchor");
        penaltyGuard.requireNoHistory(raceRepository.findByMatchId(matchId));
        disqualificationGuard.requireNoHistory(raceRepository.findByMatchId(matchId));
		Team team = teamRepository.findById(walkoverTeamId)
				.orElseThrow(() -> new EntityNotFoundException("Team", walkoverTeamId));
		match.setWalkoverTeam(team);
		match.setHomeScore(null);
		match.setAwayScore(null);
		matchRepository.save(match);
		pickWindows.closeCompletedForSeason(match.getMatchday().getSeason().getId());
		log.info("Set walkover for match {} — team {}", matchId, walkoverTeamId);
	}

    @Transactional
    public void markChannelArchived(UUID id) {
        var match = findById(id);
        var seasonId = match.getMatchday().getSeason().getId();
		seasonRepository.findByIdForUpdate(seasonId).orElseThrow();
        entityManager.refresh(match, LockModeType.PESSIMISTIC_WRITE);
        if (!seasonId.equals(match.getMatchday().getSeason().getId())) throw new BusinessRuleException("The pairing moved; reload before archiving");
        incidentGuard.requireChannelArchival(match);
        match.setDiscordChannelArchivedAt(org.ctc.util.ServerTime.now(clock));
        matchRepository.save(match);
    }

	public CreateFormData getCreateFormData(UUID matchdayId) {
		var matchday = matchdayRepository.findById(matchdayId)
				.orElseThrow(() -> new EntityNotFoundException("Matchday", matchdayId));
		return new CreateFormData(matchday, matchGroups.teamChoices(matchday));
	}

	/**
	 * Creates a match with automatic first leg (Race) creation.
	 * Throws IllegalStateException for a team paired with itself or given a second bye or a second match without an opponent, and if the matchday already has a match of the
	 * two teams, in either orientation, also one that a parallel call just created.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Match createMatch(UUID matchdayId, UUID homeTeamId, UUID awayTeamId, boolean bye) {
		var matchday = matchdayRepository.findById(matchdayId)
				.orElseThrow(() -> new EntityNotFoundException("Matchday", matchdayId));
		seasonRepository.findByIdForUpdate(matchday.getSeason().getId())
				.orElseThrow(() -> new EntityNotFoundException("Season", matchday.getSeason().getId()));
		var homeTeam = teamRepository.findById(homeTeamId)
				.orElseThrow(() -> new EntityNotFoundException("Team", homeTeamId));
		var awayTeam = bye ? null : (awayTeamId != null ? teamRepository.findById(awayTeamId).orElse(null) : null);

		if (bye && matchRepository.existsByMatchdayIdAndHomeTeamIdAndByeTrue(matchdayId, homeTeamId)) {
			throw new IllegalStateException(homeTeam.getShortName() + " already has a bye on this matchday");
		}
		if (!bye && awayTeam == null && matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamIsNullAndByeFalse(matchdayId, homeTeamId)) {
			throw new IllegalStateException(homeTeam.getShortName() + " already has a match without an opponent on this matchday");
		}
		if (!bye && awayTeam != null) {
			if (homeTeamId.equals(awayTeamId)) {
				throw new IllegalStateException("A team cannot play against itself");
			}
			if (matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchdayId, homeTeam.getId(), awayTeam.getId())) {
				throw new IllegalStateException(
						"Match already exists: " + homeTeam.getShortName() + " vs " + awayTeam.getShortName());
			}
			if (matchRepository.existsByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchdayId, awayTeam.getId(), homeTeam.getId())) {
				throw new IllegalStateException(
						"Match already exists: " + awayTeam.getShortName() + " vs " + homeTeam.getShortName());
			}
		}

		var rejection = matchGroups.rejection(matchday, homeTeam, awayTeam);
		if (rejection != null) {
			throw new IllegalStateException(rejection);
		}

		var match = createMatchWithLegs(matchday, homeTeam, awayTeam, bye);

		log.info("Created match: {} {} on {}",
				homeTeam.getShortName(),
				bye ? "bye" : "vs " + (awayTeam != null ? awayTeam.getShortName() : "?"),
				matchday.getLabel());

		return match;
	}

	/**
	 * Creates a match and one Race per leg configured on the phase; a bye has a single race. The match itself keeps
	 * the caller-supplied home/away teams (so {@code match.homeTeam} corresponds to leg 1);
	 * only even-numbered legs (2nd, 4th, ...) get swapped home/away via Race overrides.
	 * Caller is responsible for duplicate checks and logging.
	 */
	@Transactional
	public Match createMatchWithLegs(Matchday requestedMatchday, Team homeTeam, Team awayTeam, boolean bye) {
		var matchday = matchdayRepository.findById(requestedMatchday.getId())
				.orElseThrow(() -> new EntityNotFoundException("Matchday", requestedMatchday.getId()));
		seasonRepository.findByIdForUpdate(matchday.getSeason().getId())
				.orElseThrow(() -> new EntityNotFoundException("Season", matchday.getSeason().getId()));
		var rejection = MainTeamRule.pairingRejection(matchday.getSeason(), homeTeam, awayTeam);
		if (rejection != null) {
			throw new IllegalStateException(rejection);
		}
		var match = new Match(matchday, homeTeam, awayTeam);
		match.setBye(bye);
		match = matchRepository.save(match);

		int legs = bye ? 1 : matchday.getPhase().getLegs();
		for (int leg = 0; leg < legs; leg++) {
			var race = new Race();
			race.setMatchday(matchday);
			race.setMatch(match);
			if (leg % 2 != 0 && !bye) {
				race.setHomeTeamOverride(awayTeam);
				race.setAwayTeamOverride(homeTeam);
			}
			raceRepository.save(race);
		}
		return match;
	}

	/**
	 * Adds an additional leg (Race) to an existing match, reversed when the match has more regular than reversed legs.
	 * Returns the match. Throws IllegalStateException (with matchday ID prefix) if max legs reached.
	 */
	@Transactional
	public Match addLeg(UUID matchId) {
		scoreLocks.lockMatch(matchId);
		var match = matchRepository.findById(matchId)
				.orElseThrow(() -> new EntityNotFoundException("Match", matchId));
		var matchday = match.getMatchday();
		int maxLegs = match.isBye() ? 1 : matchday.getPhase().getLegs();

		if (match.getRaces().size() >= maxLegs) {
			throw new IllegalStateException("Maximum races reached (" + maxLegs + ")");
		}

		var race = new Race();
		race.setMatchday(matchday);
		race.setMatch(match);
		long reversed = match.getRaces().stream().filter(Race::hasTeamOverrides).count();
		if (match.getRaces().size() - reversed > reversed && !match.isBye()) {
			race.setHomeTeamOverride(match.getAwayTeam());
			race.setAwayTeamOverride(match.getHomeTeam());
		}
		match.getRaces().add(race);
		raceRepository.save(race);

		log.info("Added leg {} for match {} vs {}",
				match.getRaces().size(), match.getHomeTeam().getShortName(),
				match.getAwayTeam() != null ? match.getAwayTeam().getShortName() : "bye");

		return match;
	}

	/**
	 * Returns the matchday ID for a given match (useful for redirects).
	 */
	public UUID getMatchdayId(UUID matchId) {
		return matchRepository.findById(matchId)
				.orElseThrow(() -> new EntityNotFoundException("Match", matchId))
				.getMatchday().getId();
	}

	/**
	 * Deletes a match and returns the matchday ID for redirect purposes.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public UUID deleteMatch(UUID matchId) {
		var match = matchRepository.findById(matchId)
				.orElseThrow(() -> new EntityNotFoundException("Match", matchId));
        UUID seasonId = match.getMatchday().getSeason().getId();
		seasonRepository.findByIdForUpdate(seasonId).orElseThrow();
        raceRepository.findBySeasonForSelectionUpdate(seasonId);
        entityManager.refresh(match, LockModeType.PESSIMISTIC_WRITE);
        if (!seasonId.equals(match.getMatchday().getSeason().getId())) {
            throw new BusinessRuleException("The pairing moved while deleting. Reload it and try again.");
        }
		var matchdayId = match.getMatchday().getId();
		match.getRaces().forEach(PlayoffDecisionGuard::requireOpen);
        pickGuard.requireNoHistory(match.getRaces());
        incidentGuard.requireMatchDeletion(match);
        penaltyGuard.requireNoHistory(match.getRaces());
        disqualificationGuard.requireNoHistory(match.getRaces());
		raceLineupRepository.deleteAll(raceLineupRepository.findByRaceIdIn(match.getRaces().stream().map(Race::getId).toList()));
		var races = List.copyOf(match.getRaces());
		var scoredMatchups = ScoringService.scoredMatchups(races);
		matchRepository.delete(match);
		matchRepository.flush();
		PlayoffRaceNames.renameAfterDeletion(races, raceRepository, matchdayRepository);
		scoredMatchups.forEach(scoringService::recomputePlayoffMatchupScores);
		log.info("Deleted match: {} vs {}", match.getHomeTeam().getShortName(),
				match.getAwayTeam() != null ? match.getAwayTeam().getShortName() : "bye");
		return matchdayId;
	}

	/**
	 * The matchday and the teams that may play on it.
	 */
	public record CreateFormData(Matchday matchday, List<MatchGroupService.TeamChoice> teams) {
	}

	public record MatchDetailData(
			Match match,
			List<ArchiveCategory> archiveCategories,
			String defaultSelectionId) {
	}
}
