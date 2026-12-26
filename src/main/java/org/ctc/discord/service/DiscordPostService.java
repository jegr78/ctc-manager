package org.ctc.discord.service;

import static org.springframework.util.StringUtils.hasText;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.Principal;
import java.util.UUID;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashMap;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.service.PickPublicationService;
import org.ctc.domain.model.PickPublicationOutput;
import org.ctc.domain.model.PickDisclosureField;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.picks.PreparedPickPublication;
import org.ctc.domain.repository.RaceRepository;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.MatchPreviewPreFlightResult;
import org.ctc.admin.service.BroadcastGraphicService;
import org.ctc.admin.service.LineupGraphicService;
import org.ctc.admin.service.LobbySettingsGraphicService;
import org.ctc.admin.service.MatchResultsGraphicService;
import org.ctc.admin.service.MatchdayResultsGraphicService;
import org.ctc.admin.service.PowerRankingsGraphicService;
import org.ctc.admin.service.ProvisionalScoresGraphicService;
import org.ctc.admin.service.ResultsGraphicService;
import org.ctc.admin.service.SettingsGraphicService;
import org.ctc.admin.service.TeamCardService;
import org.ctc.discord.DiscordEmojiCache;
import org.ctc.discord.DiscordHostValidator;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordTimestamps;
import org.ctc.discord.DiscordWebhookClient;
import org.ctc.discord.dto.Channel;
import org.ctc.discord.dto.ChannelModifyRequest;
import org.ctc.discord.dto.DiscordPostRef;
import org.ctc.discord.dto.Embed;
import org.ctc.discord.dto.EmbedField;
import org.ctc.discord.dto.NamedAttachment;
import org.ctc.discord.dto.ThreadMetadata;
import org.ctc.discord.dto.WebhookMessage;
import org.ctc.discord.dto.WebhookPayload;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.exception.DiscordApiExceptionMapper;
import org.ctc.discord.exception.DiscordNotFoundException;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.model.DiscordPost;
import org.ctc.discord.model.DiscordPostType;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.util.ServerTime;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Slf4j
public class DiscordPostService {

	private static final Pattern WEBHOOK_URL_PATTERN =
			Pattern.compile("^https?://[^/]+(?:/api)?(?:/v\\d+)?/webhooks/(\\d+)/([^/?]+)(?:\\?.*)?$");

	private static final String UPLOADS_PREFIX = "/uploads/";
	private static final int MAX_CONTENT_LENGTH = 2000;
	private static final String TEAMS_MISSING = "Assign both teams first";

	private final DiscordWebhookClient webhookClient;
	private final DiscordRestClient restClient;
	private final DiscordPostRepository discordPostRepository;
	private final DiscordHostValidator hostValidator;
	private final DiscordGlobalConfigService globalConfigService;
	private final Clock clock;
	private final TeamCardService teamCardService;
	private final SeasonTeamRepository seasonTeamRepository;
	private final SettingsGraphicService settingsGraphicService;
	private final LobbySettingsGraphicService lobbySettingsGraphicService;
	private final LineupGraphicService lineupGraphicService;
	private final RaceLineupRepository raceLineupRepository;
	private final MatchResultsGraphicService matchResultsGraphicService;
	private final ResultsGraphicService resultsGraphicService;
	private final ProvisionalScoresGraphicService provisionalScoresGraphicService;
	private final DiscordTimestamps discordTimestamps;
	private final DiscordEmojiCache emojiCache;
	private final MatchdayResultsGraphicService matchdayResultsGraphicService;
	private final PowerRankingsGraphicService powerRankingsGraphicService;
	private final BroadcastGraphicService broadcastGraphics;
	private final Path uploadDir;
    private final PickPublicationService pickPublications;
    private final RaceRepository publicationRaces;
    private final Environment environment;
    private final ObjectMapper publicationJson;
	private final DiscordPostTargetLocks targetLocks = new DiscordPostTargetLocks(Duration.ofSeconds(60));

	public static final String DEFAULT_MATCHDAY_PAIRINGS_TEMPLATE =
			"# {{matchdayNumber}} Pairings\n\n"
					+ "- Home Teams are on the left hand side.\n"
					+ "- Deadline for the picks: {{deadline}} (use the pinned form in your private team chat channel)\n"
					+ "- Scheduled weekend for the races: {{weekend}}\n\n"
					+ "Game On! {{ctcEmoji}}";

	@SuppressFBWarnings(
			value = "EI_EXPOSE_REP2",
			justification = "Spring-managed singleton beans (DiscordWebhookClient, DiscordRestClient, DiscordPostRepository, "
					+ "DiscordHostValidator, DiscordGlobalConfigService, TeamCardService, SeasonTeamRepository, "
					+ "SettingsGraphicService, LobbySettingsGraphicService, LineupGraphicService, RaceLineupRepository, MatchResultsGraphicService, "
					+ "ResultsGraphicService, ProvisionalScoresGraphicService, DiscordTimestamps, DiscordEmojiCache, "
					+ "MatchdayResultsGraphicService, PowerRankingsGraphicService, "
					+ "BroadcastGraphicService) "
					+ "are intentionally shared by-reference — defensive copying would break framework wiring. "
					+ "Matches the implicit suppression that lombok.config adds to @RequiredArgsConstructor "
					+ "(see CLAUDE.md SpotBugs section + lombok.config invariant).")
	public DiscordPostService(
			DiscordWebhookClient webhookClient,
			DiscordRestClient restClient,
			DiscordPostRepository discordPostRepository,
			DiscordHostValidator hostValidator,
			DiscordGlobalConfigService globalConfigService,
			Clock clock,
			TeamCardService teamCardService,
			SeasonTeamRepository seasonTeamRepository,
			SettingsGraphicService settingsGraphicService,
			LobbySettingsGraphicService lobbySettingsGraphicService,
			LineupGraphicService lineupGraphicService,
			RaceLineupRepository raceLineupRepository,
			MatchResultsGraphicService matchResultsGraphicService,
			ResultsGraphicService resultsGraphicService,
			ProvisionalScoresGraphicService provisionalScoresGraphicService,
			DiscordTimestamps discordTimestamps,
			DiscordEmojiCache emojiCache,
			MatchdayResultsGraphicService matchdayResultsGraphicService,
			PowerRankingsGraphicService powerRankingsGraphicService,
			BroadcastGraphicService broadcastGraphics,
            PickPublicationService pickPublications,
            RaceRepository publicationRaces,
            Environment environment,
            ObjectMapper publicationJson,
			@Value("${app.upload-dir:uploads}") String uploadDir) {
		this.webhookClient = webhookClient;
		this.restClient = restClient;
		this.discordPostRepository = discordPostRepository;
		this.hostValidator = hostValidator;
		this.globalConfigService = globalConfigService;
		this.clock = clock;
		this.teamCardService = teamCardService;
		this.seasonTeamRepository = seasonTeamRepository;
		this.settingsGraphicService = settingsGraphicService;
		this.lobbySettingsGraphicService = lobbySettingsGraphicService;
		this.lineupGraphicService = lineupGraphicService;
		this.raceLineupRepository = raceLineupRepository;
		this.matchResultsGraphicService = matchResultsGraphicService;
		this.resultsGraphicService = resultsGraphicService;
		this.provisionalScoresGraphicService = provisionalScoresGraphicService;
		this.discordTimestamps = discordTimestamps;
		this.emojiCache = emojiCache;
		this.matchdayResultsGraphicService = matchdayResultsGraphicService;
		this.powerRankingsGraphicService = powerRankingsGraphicService;
		this.broadcastGraphics = broadcastGraphics;
		this.uploadDir = Paths.get(uploadDir).toAbsolutePath().normalize();
        this.pickPublications = pickPublications; this.publicationRaces = publicationRaces;
        this.environment = environment; this.publicationJson = publicationJson;
	}

	public boolean matchCanRenderResults(Match match) {
		if (match.getWalkoverTeam() != null) {
			return true;
		}
		List<Race> races = match.getRaces();
		return !races.isEmpty() && races.stream().allMatch(r -> org.ctc.domain.model.WalkoverScoring.isWalkover(r) || !r.getResults().isEmpty());
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postMatchResults(Match match) throws DiscordApiException {
		if (!matchCanRenderResults(match)) {
			throw new BusinessRuleException("Match results require at least one race result.");
		}
		List<Race> races = org.ctc.domain.model.TieBreakRule.ordered(match.getRaces());
		List<NamedAttachment> attachments = new ArrayList<>(races.size() + 1);
		try {
			byte[] overviewPng = matchResultsGraphicService.generateMatchResults(match);
			attachments.add(new NamedAttachment("match-results.png", overviewPng));
			for (int i = 0; match.getWalkoverTeam() == null && i < races.size(); i++) {
				if (org.ctc.domain.model.WalkoverScoring.isWalkover(races.get(i))) continue;
                byte[] racePng = readPng(resultsGraphicService.generateResults(races.get(i)));
				attachments.add(new NamedAttachment(RaceNumbering.isNumbered(races.get(i)) ? "race-" + (i + 1) + "-results.png" : "race-results.png", racePng));
			}
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
		return postOrEdit(
				match.getDiscordChannelId(),
				match.getDiscordChannelWebhookUrl(),
				DiscordPostType.MATCH_RESULTS,
				WebhookPayload.empty(),
				attachments,
				DiscordPostRef.match(match));
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postSchedule(Match match) throws DiscordApiException {
		Instant firstRaceTime = firstRaceTime(match)
				.orElseThrow(() -> new BusinessRuleException(
						"Schedule requires at least one race with a scheduled time."));
		WebhookPayload payload = buildSchedulePayload(match, firstRaceTime);
		return postOrEdit(
				match.getDiscordChannelId(),
				match.getDiscordChannelWebhookUrl(),
				DiscordPostType.SCHEDULE,
				payload,
				List.of(),
				DiscordPostRef.match(match));
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void autoEditScheduleIfNeeded(Match match) throws DiscordApiException {
		Optional<DiscordPost> existing = discordPostRepository
				.findByChannelIdAndPostTypeAndMatchId(
						match.getDiscordChannelId(), DiscordPostType.SCHEDULE, match.getId());
		if (existing.isEmpty()) {
			return;
		}
		Optional<Instant> firstRaceTime = firstRaceTime(match);
		if (firstRaceTime.isEmpty()) {
			return;
		}
		WebhookPayload payload = buildSchedulePayload(match, firstRaceTime.get());
		deliver(
				match.getDiscordChannelId(),
				match.getDiscordChannelWebhookUrl(),
				DiscordPostType.SCHEDULE,
				payload,
				List.of(),
				DiscordPostRef.match(match),
				null,
				false);
	}

	private static Optional<Instant> firstRaceTime(Match match) {
		return match.getRaces().stream()
				.map(Race::getDateTime)
				.filter(Objects::nonNull)
				.min(Comparator.naturalOrder());
	}

	public String resolveAnnouncementChannelId(String webhookUrl) {
		return parseWebhookUrl(webhookUrl).id();
	}

	public MatchPreviewPreFlightResult canPostMatchPreview(Match match) {
		if (!match.hasTwoTeams()) {
			return new MatchPreviewPreFlightResult(false, TEAMS_MISSING);
		}
		DiscordGlobalConfig config = globalConfigService.getOrInitialize();
		if (!hasText(match.getDiscordTeaser())) {
			return new MatchPreviewPreFlightResult(false, "Add a teaser text on Match-Edit first");
		}
		if (!matchHasCompleteSettings(match)) {
			return new MatchPreviewPreFlightResult(false, "Configure Race Settings for all races first");
		}
		if (!matchHasCompleteLineups(match)) {
			return new MatchPreviewPreFlightResult(false, "Configure Race Lineups for all races first");
		}
		Optional<Instant> firstRaceTime = firstRaceTime(match);
		if (firstRaceTime.isEmpty()) {
			return new MatchPreviewPreFlightResult(false, "Set Race date+time first");
		}
		String webhookUrl = config.getAnnouncementWebhookUrl();
		if (!hasText(webhookUrl)) {
			return new MatchPreviewPreFlightResult(false, "Configure announcement-webhook in Discord settings");
		}
		int excess = excessCharacters(buildMatchPreviewMarkdown(match, config, firstRaceTime.get()));
		if (excess > 0) {
			return new MatchPreviewPreFlightResult(false, "Shorten the teaser by " + excess
					+ " characters; the whole preview may have " + MAX_CONTENT_LENGTH);
		}
		return new MatchPreviewPreFlightResult(true, null);
	}

	private static int excessCharacters(String content) {
		return Math.max(0, content.length() - MAX_CONTENT_LENGTH);
	}

    public DiscordPost postMatchPreview(Match match) throws DiscordApiException {
        return postMatchPreview(match, null);
    }

    public DiscordPost postMatchPreview(Match match, Principal principal) throws DiscordApiException {
        loadExpiredEmojis();
		DiscordGlobalConfig config = globalConfigService.getOrInitialize();
		MatchPreviewPreFlightResult pre = canPostMatchPreview(match);
		if (!pre.canPost()) {
			throw new BusinessRuleException("Cannot post Match Preview: " + pre.disabledReason());
		}
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return publishPickBundle(match, PickPublicationOutput.MATCH_PREVIEW, principal);
		String webhookUrl = config.getAnnouncementWebhookUrl();
		String channelId = parseWebhookUrl(webhookUrl).id();
		Instant firstRaceTime = firstRaceTime(match).orElseThrow();
		String content = buildMatchPreviewMarkdown(match, config, firstRaceTime);
		List<NamedAttachment> attachments = buildMatchPreviewAttachments(match);
		return postOrEdit(
				channelId,
				webhookUrl,
				DiscordPostType.MATCH_PREVIEW,
				new WebhookPayload(content, List.of()),
				attachments,
				DiscordPostRef.match(match));
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void autoEditMatchPreviewIfNeeded(Match match) throws DiscordApiException {
		DiscordGlobalConfig config = globalConfigService.getOrInitialize();
		String webhookUrl = config.getAnnouncementWebhookUrl();
		if (!hasText(webhookUrl)) {
			return;
		}
		String channelId = parseWebhookUrl(webhookUrl).id();
		Optional<DiscordPost> existing = discordPostRepository
				.findByChannelIdAndPostTypeAndMatchId(channelId, DiscordPostType.MATCH_PREVIEW, match.getId());
		if (existing.isEmpty()) {
			return;
		}
		Optional<Instant> firstRaceTime = firstRaceTime(match);
		if (firstRaceTime.isEmpty()) {
			return;
		}
		loadExpiredEmojis();
		String content = buildMatchPreviewMarkdown(match, config, firstRaceTime.get());
		if (excessCharacters(content) > 0) {
			throw new DiscordTransientException("The changed preview is longer than " + MAX_CONTENT_LENGTH
					+ " characters. Shorten the teaser.", null, true);
		}
		List<NamedAttachment> attachments = buildMatchPreviewAttachments(match, false);
		deliver(
				channelId,
				webhookUrl,
				DiscordPostType.MATCH_PREVIEW,
				new WebhookPayload(content, List.of()),
				attachments,
				DiscordPostRef.match(match),
				null,
				false);
	}

	/** Runs before a message is built for sending, never for viewing a page; a failed read keeps the known emoji. */
	private void loadExpiredEmojis() {
		if (emojiCache.isFresh()) {
			return;
		}
		String guildId = globalConfigService.getOrInitialize().getGuildId();
		if (!hasText(guildId)) {
			return;
		}
		try {
			emojiCache.refresh(restClient.fetchGuildEmojis(guildId));
		} catch (DiscordApiException | RuntimeException unavailable) {
			log.warn("Discord emoji could not be loaded: {}", unavailable.getClass().getSimpleName());
		}
	}

	private String buildMatchPreviewMarkdown(Match match, DiscordGlobalConfig config, Instant firstRaceTime) {
		String seasonName = match.getMatchday().getSeason().getName();
		String matchdayLabel = match.getMatchday().getLabel();
		String homeShort = match.getHomeTeam().getShortName();
		String awayShort = match.getAwayTeam().getShortName();
		String teaser = match.getDiscordTeaser();
		String dateLine = discordTimestamps.longDateTime(firstRaceTime);
		String streamLine = hasText(match.getStreamLink())
				? match.getStreamLink()
				: "TBA";
		String homeEmoji = emojiCache.emojiFor(match.getHomeTeam().getParentOrSelf().getShortName());
		String vsEmoji = emojiCache.emojiFor(config.getVsEmojiName());
		String awayEmoji = emojiCache.emojiFor(match.getAwayTeam().getParentOrSelf().getShortName());
		return "# " + seasonName + "\n"
				+ "## " + matchdayLabel + "\n"
				+ "### " + homeShort + " vs. " + awayShort + "\n\n"
				+ teaser + "\n\n"
				+ "- Date: " + dateLine + "\n"
				+ "- Stream: " + streamLine + "\n\n"
				+ "Game On! " + homeEmoji + " " + vsEmoji + " " + awayEmoji;
	}

	public MatchPreviewPreFlightResult canPostMatchdayResults(Matchday matchday, DiscordGlobalConfig config) {
		if (!allNonByeMatchesFinal(matchday)) {
			return new MatchPreviewPreFlightResult(false, "Mark all matches as final first");
		}
		String threadId = matchday.getSeason().getDiscordRaceResultsThreadId();
		if (!hasText(threadId)) {
			return new MatchPreviewPreFlightResult(false, "Link a race-results thread on the Season page first");
		}
		String webhookUrl = config.getRaceResultsForumWebhookUrl();
		if (!hasText(webhookUrl)) {
			return new MatchPreviewPreFlightResult(false, "Configure race-results forum-webhook in Discord settings");
		}
		return new MatchPreviewPreFlightResult(true, null);
	}

	public MatchPreviewPreFlightResult canPostPowerRankings(Matchday matchday, DiscordGlobalConfig config) {
		String threadId = matchday.getSeason().getDiscordRaceResultsThreadId();
		if (!hasText(threadId)) {
			return new MatchPreviewPreFlightResult(false, "Link a race-results thread on the Season page first");
		}
		String webhookUrl = config.getRaceResultsForumWebhookUrl();
		if (!hasText(webhookUrl)) {
			return new MatchPreviewPreFlightResult(false, "Configure race-results forum-webhook in Discord settings");
		}
		return new MatchPreviewPreFlightResult(true, null);
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postMatchdayResults(Matchday matchday) throws DiscordApiException {
		DiscordGlobalConfig config = globalConfigService.getOrInitialize();
		MatchPreviewPreFlightResult pre = canPostMatchdayResults(matchday, config);
		if (!pre.canPost()) {
			throw new BusinessRuleException("Cannot post Match Day Results: " + pre.disabledReason());
		}
		String threadId = matchday.getSeason().getDiscordRaceResultsThreadId();
		String webhookUrl = config.getRaceResultsForumWebhookUrl();
		String channelId = parseWebhookUrl(webhookUrl).id();
		byte[] png;
		try {
			png = matchdayResultsGraphicService.generateResults(matchday);
		} catch (DiscordApiException e) {
			throw e;
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
		String filename = "matchday-results-" + slug(matchday.getLabel()) + ".png";
		NamedAttachment attachment = new NamedAttachment(filename, png);
		return postOrEdit(
				channelId,
				webhookUrl,
				DiscordPostType.MATCHDAY_OVERVIEW,
				WebhookPayload.empty(),
				List.of(attachment),
				DiscordPostRef.matchday(matchday),
				threadId);
	}

	public MatchPreviewPreFlightResult canPostMatchdayPairings(Matchday matchday, DiscordGlobalConfig config) {
		if (matchday.getPickDeadline() == null) {
			return new MatchPreviewPreFlightResult(false, "Set pick deadline first");
		}
		if (!hasText(matchday.getScheduledWeekend())) {
			return new MatchPreviewPreFlightResult(false, "Set scheduled weekend first");
		}
		List<Match> nonByeMatches = matchday.getMatches().stream()
				.filter(m -> !m.isBye())
				.toList();
		if (nonByeMatches.isEmpty()) {
			return new MatchPreviewPreFlightResult(false, "Add at least one non-bye match to the matchday first");
		}
		boolean allMatchesHaveTeams = nonByeMatches.stream()
				.allMatch(m -> m.getHomeTeam() != null && m.getAwayTeam() != null);
		if (!allMatchesHaveTeams) {
			return new MatchPreviewPreFlightResult(false, "Assign teams to all matches first");
		}
		String webhookUrl = config.getAnnouncementWebhookUrl();
		if (!hasText(webhookUrl)) {
			return new MatchPreviewPreFlightResult(false, "Configure announcement-webhook in Discord settings");
		}
		int excess = excessCharacters(buildMatchdayPairingsMarkdown(matchday, config));
		if (excess > 0) {
			return new MatchPreviewPreFlightResult(false, "Shorten the pairings template in Discord settings by " + excess
					+ " characters; the message may have " + MAX_CONTENT_LENGTH);
		}
		return new MatchPreviewPreFlightResult(true, null);
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postMatchdayPairings(Matchday matchday) throws DiscordApiException {
		loadExpiredEmojis();
		DiscordGlobalConfig config = globalConfigService.getOrInitialize();
		MatchPreviewPreFlightResult pre = canPostMatchdayPairings(matchday, config);
		if (!pre.canPost()) {
			throw new BusinessRuleException("Cannot post Matchday Pairings: " + pre.disabledReason());
		}
		String webhookUrl = config.getAnnouncementWebhookUrl();
		String channelId = parseWebhookUrl(webhookUrl).id();
		String content = buildMatchdayPairingsMarkdown(matchday, config);
		byte[] png;
		try {
			png = broadcastGraphics.matchdayPairings(matchday);
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
		String filename = "matchday-pairings-" + slug(matchday.getLabel()) + ".png";
		NamedAttachment attachment = new NamedAttachment(filename, png);
		return postOrEdit(
				channelId,
				webhookUrl,
				DiscordPostType.MATCHDAY_PAIRINGS,
				new WebhookPayload(content, List.of()),
				List.of(attachment),
				DiscordPostRef.matchday(matchday));
	}

	public MatchPreviewPreFlightResult canPostMatchdaySchedule(Matchday matchday, DiscordGlobalConfig config) {
		List<Match> nonByeMatches = matchday.getMatches().stream()
				.filter(m -> !m.isBye())
				.toList();
		if (nonByeMatches.isEmpty()) {
			return new MatchPreviewPreFlightResult(false, "Add at least one non-bye match to the matchday first");
		}
		if (!nonByeMatches.stream().allMatch(Match::hasTwoTeams)) {
			return new MatchPreviewPreFlightResult(false, "Assign teams to all matches first");
		}
		boolean allMatchesHaveRaceTime = nonByeMatches.stream()
				.allMatch(m -> firstRaceTime(m).isPresent());
		if (!allMatchesHaveRaceTime) {
			return new MatchPreviewPreFlightResult(false, "Set Race date+time for all matches first");
		}
		String webhookUrl = config.getAnnouncementWebhookUrl();
		if (!hasText(webhookUrl)) {
			return new MatchPreviewPreFlightResult(false, "Configure announcement-webhook in Discord settings");
		}
		return new MatchPreviewPreFlightResult(true, null);
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postMatchdaySchedule(Matchday matchday) throws DiscordApiException {
		DiscordGlobalConfig config = globalConfigService.getOrInitialize();
		MatchPreviewPreFlightResult pre = canPostMatchdaySchedule(matchday, config);
		if (!pre.canPost()) {
			throw new BusinessRuleException("Cannot post Matchday Schedule: " + pre.disabledReason());
		}
		String webhookUrl = config.getAnnouncementWebhookUrl();
		String channelId = parseWebhookUrl(webhookUrl).id();
		byte[] png;
		try {
			png = broadcastGraphics.matchdaySchedule(matchday);
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
		String filename = "matchday-schedule-" + slug(matchday.getLabel()) + ".png";
		NamedAttachment attachment = new NamedAttachment(filename, png);
		return postOrEdit(
				channelId,
				webhookUrl,
				DiscordPostType.MATCHDAY_SCHEDULE,
				WebhookPayload.empty(),
				List.of(attachment),
				DiscordPostRef.matchday(matchday));
	}

	private String buildMatchdayPairingsMarkdown(Matchday matchday, DiscordGlobalConfig config) {
		String template = hasText(config.getMatchdayPairingsTemplate())
				? config.getMatchdayPairingsTemplate()
				: DEFAULT_MATCHDAY_PAIRINGS_TEMPLATE;
		String matchdayNumber = matchday.getLabel() != null ? matchday.getLabel() : "?";
		String deadline = matchday.getPickDeadline() != null
				? discordTimestamps.longDateTime(matchday.getPickDeadline())
				: "_TBD_";
		String weekend = hasText(matchday.getScheduledWeekend())
				? matchday.getScheduledWeekend()
				: "_TBD_";
		String ctcEmoji = emojiCache.emojiFor(config.getVsEmojiName());
		return template
				.replace("{{matchdayNumber}}", matchdayNumber)
				.replace("{{deadline}}", deadline)
				.replace("{{weekend}}", weekend)
				.replace("{{ctcEmoji}}", ctcEmoji);
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postPowerRankings(Matchday matchday) throws DiscordApiException {
		DiscordGlobalConfig config = globalConfigService.getOrInitialize();
		MatchPreviewPreFlightResult pre = canPostPowerRankings(matchday, config);
		if (!pre.canPost()) {
			throw new BusinessRuleException("Cannot post Power Rankings: " + pre.disabledReason());
		}
		String threadId = matchday.getSeason().getDiscordRaceResultsThreadId();
		String webhookUrl = config.getRaceResultsForumWebhookUrl();
		String channelId = parseWebhookUrl(webhookUrl).id();
		Season season = matchday.getSeason();
		int year = season.getYear();
		int number = season.getNumber();
		List<java.util.UUID> teamIds = powerRankingsGraphicService.loadTeamsForSeasonGroup(year, number).stream()
				.map(org.ctc.admin.dto.RankedTeamData::teamId)
				.toList();
		String subtitle = matchday.getLabel();
		byte[] png;
		try {
			png = broadcastGraphics.powerRankings(year, number, subtitle, teamIds);
		} catch (DiscordApiException e) {
			throw e;
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
		String filename = "power-rankings-" + slug(matchday.getLabel()) + ".png";
		NamedAttachment attachment = new NamedAttachment(filename, png);
		return postOrEdit(
				channelId,
				webhookUrl,
				DiscordPostType.POWER_RANKINGS,
				WebhookPayload.empty(),
				List.of(attachment),
				DiscordPostRef.matchday(matchday),
				threadId);
	}

	public MatchPreviewPreFlightResult canPostStandings(Season season, DiscordGlobalConfig config) {
		String threadId = season.getDiscordStandingsThreadId();
		if (!hasText(threadId)) {
			return new MatchPreviewPreFlightResult(false, "Link a standings forum-thread above first");
		}
		String webhookUrl = config.getStandingsForumWebhookUrl();
		if (!hasText(webhookUrl)) {
			return new MatchPreviewPreFlightResult(false, "Configure standings forum-webhook in Discord settings");
		}
		return new MatchPreviewPreFlightResult(true, null);
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postStandings(Season season, SeasonPhase phase) throws DiscordApiException {
		DiscordGlobalConfig config = globalConfigService.getOrInitialize();
		MatchPreviewPreFlightResult pre = canPostStandings(season, config);
		if (!pre.canPost()) {
			throw new BusinessRuleException("Cannot post Standings: " + pre.disabledReason());
		}
		String threadId = season.getDiscordStandingsThreadId();
		String webhookUrl = config.getStandingsForumWebhookUrl();
		String channelId = parseWebhookUrl(webhookUrl).id();
		List<byte[]> pngs;
		try {
			pngs = broadcastGraphics.standings(season, phase);
		} catch (DiscordApiException e) {
			throw e;
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
		List<NamedAttachment> attachments = buildStandingsAttachments(phase, pngs);
		return postOrEdit(
				channelId,
				webhookUrl,
				DiscordPostType.STANDINGS,
				WebhookPayload.empty(),
				attachments,
				DiscordPostRef.seasonPhase(season, phase),
				threadId);
	}

	private static List<NamedAttachment> buildStandingsAttachments(SeasonPhase phase, List<byte[]> pngs) {
		String typeSlug = phase.getPhaseType().name().toLowerCase(java.util.Locale.ROOT);
		if (phase.getLayout() != PhaseLayout.GROUPS || pngs.size() == 1) {
			return List.of(new NamedAttachment("standings-" + typeSlug + ".png", pngs.get(0)));
		}
		List<SeasonPhaseGroup> groups = phase.getGroups().stream()
				.sorted(Comparator.comparingInt(SeasonPhaseGroup::getSortIndex))
				.toList();
		List<NamedAttachment> out = new ArrayList<>(pngs.size());
		for (int i = 0; i < pngs.size(); i++) {
			String groupSlug = i < groups.size() ? slug(groups.get(i).getName()) : "group-" + (i + 1);
			out.add(new NamedAttachment("standings-" + typeSlug + "-" + groupSlug + ".png", pngs.get(i)));
		}
		return out;
	}

	private static boolean allNonByeMatchesFinal(Matchday matchday) {
		List<Match> matches = matchday.getMatches();
		if (matches.isEmpty()) {
			return false;
		}
		List<Match> contested = matches.stream().filter(m -> !m.isBye()).toList();
		if (contested.isEmpty()) {
			return false;
		}
		return contested.stream().allMatch(m -> m.getWalkoverTeam() != null || m.getHomeScore() != null && m.getAwayScore() != null);
	}

	private static String slug(String label) {
		return label.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
	}

	private List<NamedAttachment> buildMatchPreviewAttachments(Match match) throws DiscordApiException {
        return buildMatchPreviewAttachments(match, true);
    }

    private List<NamedAttachment> buildMatchPreviewAttachments(Match match, boolean explicit) throws DiscordApiException {
		List<Race> races = org.ctc.domain.model.TieBreakRule.ordered(explicit ? match.getRaces() : pickPublications.lockForAutomatic(match.getId()));
		List<NamedAttachment> attachments = new ArrayList<>(races.size() * 2);
		try {
			for (int i = 0; i < races.size(); i++) {
				Race race = races.get(i);
				int n = i + 1;
                if (explicit || pickPublications.settingsReleased(race)) {
                    attachments.add(new NamedAttachment(raceFilename("settings", "-md", race, n), readPng(settingsGraphicService.generateSettings(race))));
                }
				attachments.add(new NamedAttachment(
						raceFilename("lineups", "-md", race, n),
						readPng(lineupGraphicService.generateLineup(race))));
			}
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
		return attachments;
	}

	private WebhookPayload buildSchedulePayload(Match match, Instant firstRaceTime) {
		String dateField = discordTimestamps.longDateTime(firstRaceTime)
				+ " (" + discordTimestamps.relative(firstRaceTime) + ")";
		List<EmbedField> fields = List.of(
				new EmbedField("Date", dateField, false),
				new EmbedField("Lobby Host", orTbd(match.getLobbyHost()), false),
				new EmbedField("Race Director", orTbd(match.getRaceDirector()), false),
				new EmbedField("Streamer", streamerField(match), false));
		Embed embed = new Embed("Match Schedule", null, fields);
		return new WebhookPayload(null, List.of(embed));
	}

	private static String streamerField(Match match) {
		String name = match.getStreamer();
		String link = match.getStreamLink();
		boolean hasName = hasText(name);
		boolean hasLink = hasText(link);
		if (hasName && hasLink) {
			return "[" + name + "](" + escapeMarkdownLinkUrl(link) + ")";
		}
		if (hasLink) {
			return "[Watch Stream](" + escapeMarkdownLinkUrl(link) + ")";
		}
		if (hasName) {
			return name;
		}
		return "_TBD_";
	}

	static String escapeMarkdownLinkUrl(String url) {
		return url.replace(")", "\\)")
				.replace(">", "\\>")
				.replace("<", "\\<");
	}

	private static String orTbd(String value) {
		return !hasText(value) ? "_TBD_" : value;
	}

	public boolean matchHasCompleteSettings(Match match) {
		List<Race> races = match.getRaces();
		return !races.isEmpty() && races.stream().allMatch(Race::hasAllSettings);
	}

	public boolean matchHasCompleteLineups(Match match) {
		List<Race> races = match.getRaces();
		return !races.isEmpty()
				&& races.stream().allMatch(r -> !raceLineupRepository.findByRaceId(r.getId()).isEmpty());
	}

	public boolean matchHasProvisionalData(Match match) {
		if (match.getWalkoverTeam() != null) {
			return false;
		}
		List<Race> races = match.getRaces();
		return !races.isEmpty() && races.stream().noneMatch(org.ctc.domain.model.WalkoverScoring::isWalkover)
                && races.stream().anyMatch(r -> !r.getResults().isEmpty());
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postProvisionalScores(Match match) throws DiscordApiException {
		if (!matchHasProvisionalData(match)) {
			throw new BusinessRuleException("Provisional needs at least one completed race");
		}
		List<NamedAttachment> attachments = new ArrayList<>();
		try {
			int raceNumber = 0;
			for (Race race : org.ctc.domain.model.TieBreakRule.ordered(match.getRaces())) {
				raceNumber++;
				if (race.getResults().isEmpty()) {
					continue;
				}
				byte[] png = provisionalScoresGraphicService.generateProvisional(race, raceNumber);
				attachments.add(new NamedAttachment(raceFilename("provisional", "-race-", race, raceNumber), png));
			}
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
		return postOrEdit(
				match.getDiscordChannelId(),
				match.getDiscordChannelWebhookUrl(),
				DiscordPostType.PROVISIONAL_SCORES,
				WebhookPayload.empty(),
				attachments,
				DiscordPostRef.match(match));
	}

    public DiscordPost postSettings(Match match) throws DiscordApiException {
        return postSettings(match, null);
    }

    public DiscordPost postSettings(Match match, Principal principal) throws DiscordApiException {
		if (!matchHasCompleteSettings(match)) {
			throw new BusinessRuleException("Configure settings for all races first");
		}
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return publishPickBundle(match, PickPublicationOutput.SETTINGS, principal);
		return postRaceBundle(match, DiscordPostType.SETTINGS, "settings",
				race -> readRaceGraphic(settingsGraphicService.generateSettings(race)));
	}

    public DiscordPost postLobbySettings(Match match) throws DiscordApiException {
        return postLobbySettings(match, null);
    }

    public DiscordPost postLobbySettings(Match match, Principal principal) throws DiscordApiException {
		if (!matchHasCompleteSettings(match)) {
			throw new BusinessRuleException("Configure settings for all races first");
		}
		if (match.getRaces().stream().anyMatch(race -> race.getTrack() == null)) {
			throw new BusinessRuleException("Configure a track for all races first");
		}
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return publishPickBundle(match, PickPublicationOutput.LOBBY_SETTINGS, principal);
		return postRaceBundle(match, DiscordPostType.LOBBY_SETTINGS, "lobby-settings",
				race -> readRaceGraphic(lobbySettingsGraphicService.generateLobbySettings(race)));
	}

    private DiscordPost publishPickBundle(Match match, PickPublicationOutput output, Principal principal) throws DiscordApiException {
        try {
            return sendPickBundle(match, output, principal);
        } catch (DiscordNotFoundException gone) {
            if (!gone.isUnknownMessage()) throw gone;
            return sendPickBundle(match, output, principal);
        }
    }

    private DiscordPost sendPickBundle(Match match, PickPublicationOutput output, Principal principal) throws DiscordApiException {
        String name = principal == null ? null : principal.getName();
        if (principal == null && environment.acceptsProfiles(Profiles.of("dev", "local"))) name = "development-manager";
        var actor = new ManagementPickActor(name);
        try {
            var raceIds = match.getRaces().stream().map(Race::getId).toList();
            if (output != PickPublicationOutput.LOBBY_SETTINGS) teamCardService.renderAhead(raceIds, false);
            return pickPublications.publish(raceIds, output, actor, rows -> {
                try { return preparePickBundle(match.getId(), rows, output); }
                catch (IOException failure) { throw new UncheckedIOException(failure); }
            });
        } catch (UncheckedIOException failure) { throw DiscordApiExceptionMapper.from(failure.getCause()); }
        catch (IOException failure) {
            if (failure instanceof DiscordApiException api && api.isConfirmedRejection()) throw api;
            throw new DiscordTransientException("Publication delivery is unconfirmed; reconcile the pending output before sending again", null);
        }
    }

    private PreparedPickPublication<DiscordPost> preparePickBundle(UUID expectedMatchId, List<Race> races, PickPublicationOutput output) throws IOException {
        Match match = races.getFirst().getMatch();
        var selectedIds = races.stream().map(Race::getId).collect(java.util.stream.Collectors.toSet());
        if (match == null || !expectedMatchId.equals(match.getId())
                || races.stream().anyMatch(race -> race.getMatch() == null || !expectedMatchId.equals(race.getMatch().getId()))
                || !publicationRaces.findByMatchId(expectedMatchId).stream().map(Race::getId).collect(java.util.stream.Collectors.toSet()).equals(selectedIds)) {
            throw new BusinessRuleException("Publication pairing membership changed; reload its current races");
        }
        if (races.stream().anyMatch(race -> !race.hasAllSettings())) throw new BusinessRuleException("Configure settings for all races first");
        boolean preview = output == PickPublicationOutput.MATCH_PREVIEW;
        boolean lobby = output == PickPublicationOutput.LOBBY_SETTINGS;
        DiscordPostType type = preview ? DiscordPostType.MATCH_PREVIEW : lobby ? DiscordPostType.LOBBY_SETTINGS : DiscordPostType.SETTINGS;
        String webhookUrl = preview ? globalConfigService.getOrInitialize().getAnnouncementWebhookUrl() : match.getDiscordChannelWebhookUrl();
        if (!hasText(webhookUrl)) throw new BusinessRuleException("Configure the publication webhook first");
        hostValidator.requireAllowed(webhookUrl);
        WebhookCredentials credentials = parseWebhookUrl(webhookUrl);
        String channelId = preview ? credentials.id() : match.getDiscordChannelId();
        if (!hasText(channelId)) throw new BusinessRuleException("Link a Discord channel before publishing");
        WebhookPayload payload = WebhookPayload.empty();
        if (preview) {
            if (!hasText(match.getDiscordTeaser()) || races.stream().anyMatch(race -> raceLineupRepository.findByRaceId(race.getId()).isEmpty())) {
                throw new BusinessRuleException("Match preview requires a teaser and lineups for every race");
            }
            var firstTime = races.stream().map(Race::getDateTime).filter(Objects::nonNull).min(Comparator.naturalOrder())
                    .orElseThrow(() -> new BusinessRuleException("Set Race date+time first"));
            payload = new WebhookPayload(buildMatchPreviewMarkdown(match, globalConfigService.getOrInitialize(), firstTime), List.of());
        }
        List<NamedAttachment> attachments = new ArrayList<>();
        Map<UUID, Set<PickDisclosureField>> fields = new LinkedHashMap<>();
        String templateHash = null;
        for (int index = 0; index < races.size(); index++) {
            var race = races.get(index);
            var graphic = lobby ? lobbySettingsGraphicService.renderPublication(race) : settingsGraphicService.renderPublication(race);
            if (templateHash != null && !org.ctc.domain.model.PickPublicationAttempt.hashMatches(templateHash, graphic.templateHash())) {
                throw new BusinessRuleException("Publication templates changed while rendering; retry the complete bundle");
            }
            templateHash = graphic.templateHash(); fields.put(race.getId(), graphic.fields());
            attachments.add(new NamedAttachment(raceFilename(lobby ? "lobby-settings" : "settings", preview ? "-md" : "-race-", race, index + 1), graphic.png()));
            if (preview) attachments.add(new NamedAttachment(raceFilename("lineups", "-md", race, index + 1), readPng(lineupGraphicService.generateLineup(race))));
        }
        if (attachments.size() > 10) throw new BusinessRuleException("This pairing exceeds the ten-attachment limit; publish smaller physical bundles");
        var existing = discordPostRepository.findByChannelIdAndPostTypeAndMatchId(channelId, type, expectedMatchId).orElse(null);
        Long existingId = existing == null ? null : existing.getId();
        String targetMessageId = existing == null ? null : existing.getMessageId();
        var frozen = List.copyOf(attachments); var frozenPayload = payload;
        String manifest = publicationManifest(payload, frozen);
        return new PreparedPickPublication<>(channelId, credentials.id(), targetMessageId, templateHash, manifest, fields, () -> {
            WebhookMessage response;
            try {
                response = targetMessageId == null
                        ? webhookClient.executeMultipart(webhookUrl, frozenPayload, frozen)
                        : webhookClient.editMessageWithAttachments(webhookUrl, targetMessageId, frozenPayload, frozen);
            } catch (DiscordNotFoundException gone) {
                if (gone.isUnknownMessage() && existingId != null) forgetDeletedMessage(existingId, targetMessageId);
                throw gone;
            }
            if (response == null || !hasText(response.id()) || (response.flags() & (64 | 128)) != 0
                    || !preview && !channelId.equals(response.channelId()) || targetMessageId != null && !targetMessageId.equals(response.id())) {
                throw new DiscordTransientException("Publication response is uncertain; reconcile the output before retrying", null);
            }
            return response.id();
        }, messageId -> {
            var current = discordPostRepository.findByChannelIdAndPostTypeAndMatchId(channelId, type, expectedMatchId).orElse(null);
            if (existingId == null ? current != null : current == null || !existingId.equals(current.getId()) || !Objects.equals(targetMessageId, current.getMessageId())) {
                throw new BusinessRuleException("Publication mapping changed while sending; reconciliation is required");
            }
            var row = current == null ? new DiscordPost() : current;
            if (current == null) row.setPostedAt(ServerTime.now(clock));
            row.setChannelId(channelId); row.setMessageId(messageId); row.setWebhookId(credentials.id()); row.setWebhookToken(credentials.token());
            row.setPostType(type); row.setMatchId(expectedMatchId); row.setAttachmentsReplacedAt(ServerTime.now(clock));
            return discordPostRepository.saveAndFlush(row);
        });
    }

    private void forgetDeletedMessage(Long postId, String messageId) {
        discordPostRepository.findById(postId).filter(row -> messageId.equals(row.getMessageId())).ifPresent(row -> {
            discordPostRepository.delete(row);
            log.info("{} message {} was deleted in Discord", row.getPostType(), messageId);
        });
    }

    private String publicationManifest(WebhookPayload payload, List<NamedAttachment> attachments) {
        return PickPublicationManifest.capture(payload.content(), attachments, publicationJson);
    }

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postLineups(Match match) throws DiscordApiException {
		if (!matchHasCompleteLineups(match)) {
			throw new BusinessRuleException("Configure lineups for all races first");
		}
		return postRaceBundle(match, DiscordPostType.LINEUPS, "lineups",
				race -> readRaceGraphic(lineupGraphicService.generateLineup(race)));
	}

	/** "settings-race-2.png", or "settings.png" for the only race of the match. */
	private static String raceFilename(String name, String separator, Race race, int number) {
		return name + (RaceNumbering.isNumbered(race) ? separator + number : "") + ".png";
	}

	private DiscordPost postRaceBundle(
			Match match, DiscordPostType type, String filename, RaceGraphicLoader loader)
			throws DiscordApiException {
		List<Race> races = org.ctc.domain.model.TieBreakRule.ordered(match.getRaces());
		List<NamedAttachment> attachments = new ArrayList<>(races.size());
		try {
			for (int i = 0; i < races.size(); i++) {
				byte[] bytes = loader.load(races.get(i));
				attachments.add(new NamedAttachment(raceFilename(filename, "-race-", races.get(i), i + 1), bytes));
			}
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
		return postOrEdit(
				match.getDiscordChannelId(),
				match.getDiscordChannelWebhookUrl(),
				type,
				WebhookPayload.empty(),
				attachments,
				DiscordPostRef.match(match));
	}

	private byte[] readRaceGraphic(String uploadsUrl) throws IOException {
		return readPng(uploadsUrl);
	}

	@FunctionalInterface
	private interface RaceGraphicLoader {
		byte[] load(Race race) throws IOException;
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postOrEdit(
			String channelId,
			String webhookUrl,
			DiscordPostType type,
			WebhookPayload payload,
			List<NamedAttachment> attachments,
			DiscordPostRef ref)
			throws DiscordApiException {
		return postOrEdit(channelId, webhookUrl, type, payload, attachments, ref, null);
	}

	/** Edits the stored post or sends a new message; a message that was deleted in Discord is sent again. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postOrEdit(
			String channelId,
			String webhookUrl,
			DiscordPostType type,
			WebhookPayload payload,
			List<NamedAttachment> attachments,
			DiscordPostRef ref,
			@Nullable String threadId)
			throws DiscordApiException {
		return deliver(channelId, webhookUrl, type, payload, attachments, ref, threadId, true).orElseThrow();
	}

	/** Without {@code mayCreate}, a missing or in Discord deleted message is not sent again and the result is empty. */
	private Optional<DiscordPost> deliver(
			String channelId,
			String webhookUrl,
			DiscordPostType type,
			WebhookPayload payload,
			List<NamedAttachment> attachments,
			DiscordPostRef ref,
			@Nullable String threadId,
			boolean mayCreate)
			throws DiscordApiException {
		hostValidator.requireAllowed(webhookUrl);
		if (threadId != null) {
			unarchiveIfArchived(threadId);
		}
		WebhookCredentials creds = parseWebhookUrl(webhookUrl);
		targetLocks.holdUntilCompletion(channelId + ' ' + type + ' ' + ref);
		Optional<DiscordPost> existing = switch (ref) {
			case DiscordPostRef.MatchRef m ->
					discordPostRepository.findByChannelIdAndPostTypeAndMatchId(channelId, type, m.id());
			case DiscordPostRef.RaceRef r ->
					discordPostRepository.findByChannelIdAndPostTypeAndRaceId(channelId, type, r.id());
			case DiscordPostRef.SeasonRef s -> s.phaseId() != null
					? discordPostRepository.findByChannelIdAndPostTypeAndSeasonIdAndPhaseId(
							channelId, type, s.seasonId(), s.phaseId())
					: discordPostRepository.findByChannelIdAndPostTypeAndSeasonIdAndPhaseIdIsNull(
							channelId, type, s.seasonId());
			case DiscordPostRef.MatchdayRef d ->
					discordPostRepository.findByChannelIdAndPostTypeAndMatchdayId(channelId, type, d.id());
			case DiscordPostRef.InfoGraphicRef g ->
					discordPostRepository.findByChannelIdAndPostTypeAndInfoGraphicId(channelId, type, g.id());
		};
		LocalDateTime now = ServerTime.now(clock);

		if (existing.isPresent()) {
			DiscordPost row = existing.get();
			try {
				if (attachments.isEmpty()) {
					webhookClient.editMessage(webhookUrl, row.getMessageId(), payload, threadId);
				} else {
					webhookClient.editMessageWithAttachments(
							webhookUrl, row.getMessageId(), payload, attachments, threadId);
					row.setAttachmentsReplacedAt(now);
				}
			} catch (DiscordNotFoundException gone) {
				if (!gone.isUnknownMessage()) {
					throw gone;
				}
				log.info("{} message {} for ref {} was deleted in Discord", type, row.getMessageId(), ref);
				discordPostRepository.delete(row);
				discordPostRepository.flush();
				return mayCreate
						? Optional.of(sendNew(channelId, webhookUrl, creds, type, payload, attachments, ref, threadId))
						: Optional.empty();
			}
			// A text-only edit changes no column, so the audit listener would not advance updatedAt.
			row.setUpdatedAt(now);
			DiscordPost saved = discordPostRepository.save(row);
			log.info("Edited {} for ref {} (messageId={})", type, ref, saved.getMessageId());
			return Optional.of(saved);
		}
		return mayCreate
				? Optional.of(sendNew(channelId, webhookUrl, creds, type, payload, attachments, ref, threadId))
				: Optional.empty();
	}

	private DiscordPost sendNew(
			String channelId,
			String webhookUrl,
			WebhookCredentials creds,
			DiscordPostType type,
			WebhookPayload payload,
			List<NamedAttachment> attachments,
			DiscordPostRef ref,
			@Nullable String threadId)
			throws DiscordApiException {
		WebhookMessage msg;
		try {
			msg = attachments.isEmpty()
					? webhookClient.execute(webhookUrl, payload, threadId)
					: webhookClient.executeMultipart(webhookUrl, payload, attachments, threadId);
			if (msg == null || !hasText(msg.id())) {
				throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, null);
			}
		} catch (DiscordTransientException failure) {
			throw DiscordApiExceptionMapper.fromCreation(failure);
		}
		LocalDateTime now = ServerTime.now(clock);
		DiscordPost row = new DiscordPost();
		row.setChannelId(channelId);
		row.setMessageId(msg.id());
		row.setWebhookId(creds.id());
		row.setWebhookToken(creds.token());
		row.setPostType(type);
		row.setPostedAt(now);
		if (!attachments.isEmpty()) {
			row.setAttachmentsReplacedAt(now);
		}
		ref.applyTo(row);
		DiscordPost saved = discordPostRepository.save(row);
		log.info("Posted {} for ref {} (messageId={})", type, ref, saved.getMessageId());
		return saved;
	}

	private void unarchiveIfArchived(String threadId) throws DiscordApiException {
		Channel thread = restClient.fetchChannel(threadId);
		ThreadMetadata md = thread.threadMetadata();
		if (md != null && md.isArchived()) {
			log.info("Unarchiving forum thread {} before post", threadId);
			Channel after = restClient.modifyChannel(threadId, ChannelModifyRequest.unarchive());
			ThreadMetadata afterMd = after != null ? after.threadMetadata() : null;
			if (afterMd != null && afterMd.isArchived()) {
				log.warn("Discord modifyChannel returned archived=true after unarchive attempt for thread {}", threadId);
				throw new BusinessRuleException(
						"Forum thread " + threadId
								+ " is still archived after unarchive attempt — operator must unarchive manually via Discord.");
			}
		}
	}

	public MatchPreviewPreFlightResult canPostRaceResultToForum(Race race, DiscordGlobalConfig config) {
		if (race.getResults().isEmpty()) {
			return new MatchPreviewPreFlightResult(false, "No race results yet");
		}
		Season season = race.getMatchday().getSeason();
		String threadId = season.getDiscordRaceResultsThreadId();
		if (!hasText(threadId)) {
			return new MatchPreviewPreFlightResult(false, "Link a race-results thread first");
		}
		String webhookUrl = config.getRaceResultsForumWebhookUrl();
		if (!hasText(webhookUrl)) {
			return new MatchPreviewPreFlightResult(false, "Configure race-results forum-webhook in Discord settings");
		}
		return new MatchPreviewPreFlightResult(true, null);
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postRaceResultToForumThread(Race race) throws DiscordApiException {
		DiscordGlobalConfig config = globalConfigService.getOrInitialize();
		if (!canPostRaceResultToForum(race, config).canPost()) {
			throw new BusinessRuleException(
					"Race result cannot be posted to forum-thread — check race results, linked thread, and webhook configuration.");
		}
		Season season = race.getMatchday().getSeason();
		String threadId = season.getDiscordRaceResultsThreadId();
		String webhookUrl = config.getRaceResultsForumWebhookUrl();
		WebhookCredentials creds = parseWebhookUrl(webhookUrl);
		try {
			byte[] png = resultsGraphicService.generateResultsBytes(race);
			int legNumber = race.getMatch() != null
					? org.ctc.domain.model.TieBreakRule.legNumber(race.getMatch().getRaces(), race)
					: 1;
			String matchSlug = teamSlugOrFallback(race.getMatch());
			String filename = raceFilename("race-result-" + race.getMatchday().getLabel() + "-" + matchSlug, "-race-", race, legNumber);
			NamedAttachment attachment = new NamedAttachment(filename, png);
			return postOrEdit(
					creds.id(),
					webhookUrl,
					DiscordPostType.RACE_RESULTS,
					WebhookPayload.empty(),
					List.of(attachment),
					DiscordPostRef.race(race),
					threadId);
		} catch (DiscordApiException e) {
			throw e;
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public DiscordPost postTeamCards(Match match) throws DiscordApiException {
		if (!match.hasTwoTeams()) {
			throw new BusinessRuleException("Cannot post Team Cards: " + TEAMS_MISSING);
		}
		SeasonTeam home = resolveSeasonTeam(match, match.getHomeTeam().getId());
		SeasonTeam away = resolveSeasonTeam(match, match.getAwayTeam().getId());
		ensureCardOnDisk(home);
		ensureCardOnDisk(away);
		try {
			NamedAttachment homeAtt = new NamedAttachment(
					"team-card-home.png", teamCardService.cardBefore(home, match.getMatchday()));
			NamedAttachment awayAtt = new NamedAttachment(
					"team-card-away.png", teamCardService.cardBefore(away, match.getMatchday()));
			return postOrEdit(
					match.getDiscordChannelId(),
					match.getDiscordChannelWebhookUrl(),
					DiscordPostType.TEAM_CARDS,
					WebhookPayload.empty(),
					List.of(homeAtt, awayAtt),
					DiscordPostRef.match(match));
		} catch (DiscordApiException e) {
			throw e;
		} catch (IOException e) {
			throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
		}
	}

	private SeasonTeam resolveSeasonTeam(Match match, java.util.UUID teamId) {
		return seasonTeamRepository
				.findBySeasonIdAndTeamId(match.getMatchday().getSeason().getId(), teamId)
				.orElseThrow(() -> new IllegalStateException(
						"SeasonTeam missing for season " + match.getMatchday().getSeason().getId()
								+ " and team " + teamId));
	}

	private void ensureCardOnDisk(SeasonTeam seasonTeam) {
		if (teamCardService.cardExists(seasonTeam)) {
			return;
		}
		try {
			teamCardService.generateCard(seasonTeam);
		} catch (IOException e) {
			throw new IllegalStateException(
					"Failed to generate team card for SeasonTeam " + seasonTeam.getId(), e);
		}
	}

	private byte[] readPng(String uploadsUrl) throws IOException {
		if (uploadsUrl == null || !uploadsUrl.startsWith(UPLOADS_PREFIX)) {
			throw new SecurityException("Team card URL must start with /uploads/: " + uploadsUrl);
		}
		Path file = uploadDir.resolve(uploadsUrl.substring(UPLOADS_PREFIX.length())).normalize();
		if (!file.startsWith(uploadDir)) {
			throw new SecurityException("Path traversal attempt in team card URL: " + uploadsUrl);
		}
		return Files.readAllBytes(file);
	}

	static String teamSlugOrFallback(Match match) {
		if (match == null || match.getHomeTeam() == null || match.getAwayTeam() == null) {
			return "race";
		}
		return match.getHomeTeam().getShortName() + "-vs-" + match.getAwayTeam().getShortName();
	}

	static WebhookCredentials parseWebhookUrl(String webhookUrl) {
		Matcher matcher = WEBHOOK_URL_PATTERN.matcher(webhookUrl);
		if (!matcher.matches()) {
			throw new IllegalArgumentException("Discord webhook URL does not match expected shape");
		}
		return new WebhookCredentials(matcher.group(1), matcher.group(2));
	}

	record WebhookCredentials(String id, String token) {
	}
}
