package org.ctc.admin.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.LinkedHashSet;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.MatchdayGraphicData.MatchGraphicRow;
import org.ctc.admin.dto.MatchdayGraphicData;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.*;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.StandingsService.TeamStanding;
import org.ctc.domain.service.StandingsService;
import org.springframework.core.io.ClassPathResource;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
public abstract class AbstractMatchdayGraphicService extends AbstractGraphicService implements TemplateManageable {

	private static final ZoneId LONDON_ZONE = ZoneId.of("Europe/London");
	private static final DateTimeFormatter SCHEDULE_FORMAT =
			DateTimeFormatter.ofPattern("EEE, dd MMM. HH:mm z", Locale.ENGLISH);

	protected final StandingsService standingsService;
	protected final SeasonTeamRepository seasonTeamRepository;

	protected AbstractMatchdayGraphicService(TemplateEngine templateEngine,
	                                         StandingsService standingsService,
	                                         SeasonTeamRepository seasonTeamRepository,
	                                         String uploadDir) {
		super(templateEngine, uploadDir);
		this.standingsService = standingsService;
		this.seasonTeamRepository = seasonTeamRepository;
	}

	protected abstract String getTemplateFileName();

	protected abstract String getDefaultTemplatePath();

	public MatchdayGraphicData prepareBaseContext(Matchday matchday) {
		return prepareBaseContext(matchday, null);
	}

	/**
	 * All matches of the matchday with the group at each match, or only those of one group with the group in the label.
	 * Seeds and records come from the table of the match's group, see {@link #shownStandings}.
	 */
	public MatchdayGraphicData prepareBaseContext(Matchday matchday, UUID groupId) {
		var season = matchday.getSeason();
		var phase = matchday.getPhase();
		var groups = standingsService.groupsOf(phase);
		var matches = matchday.getMatches().stream().filter(Match::hasTwoTeams)
				.filter(match -> groupId == null || groups.contains(match, groupId)).toList();
		Map<UUID, Integer> seedMap = new HashMap<>();
		Map<UUID, TeamStanding> standingMap = new HashMap<>();
		var shownGroups = new LinkedHashSet<UUID>();
		matches.stream().map(groups::of).filter(Objects::nonNull).forEach(group -> shownGroups.add(group.getId()));
		if (matches.stream().anyMatch(match -> groups.of(match) == null)) shownGroups.add(null);
		for (var shownGroup : shownGroups) {
			var standings = shownStandings(matchday, shownGroup);
			for (int i = 0; i < standings.size(); i++) {
				var standing = standings.get(i);
				seedMap.putIfAbsent(standing.getTeam().getId(), i + 1);
				standingMap.putIfAbsent(standing.getTeam().getId(), standing);
			}
		}

		Map<UUID, SeasonTeam> seasonTeamMap = new HashMap<>();
		for (var st : seasonTeamRepository.findBySeasonId(season.getId())) {
			seasonTeamMap.put(st.getTeam().getId(), st);
		}

		var rows = matches.stream()
				.sorted(Comparator.comparing(this::getEarliestDateTime, Comparator.nullsLast(Comparator.<Instant>naturalOrder()))
						.thenComparing(match -> groups.of(match) == null ? Integer.MAX_VALUE : groups.of(match).getSortIndex()))
				.map(m -> buildMatchRow(m, seedMap, standingMap, seasonTeamMap,
						groupId == null && groups.of(m) != null ? groups.of(m).getName() : null))
				.toList();

		return new MatchdayGraphicData(
				groupId == null ? matchday.getLabel() : matchday.getLabel() + " · " + groupName(phase, groupId),
				season.getName(),
				String.valueOf(season.getYear()),
				encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"),
				encodeClasspathResource(FONT_CLASSPATH, "font/woff2"),
				rows,
				season.title()
		);
	}

	/** The table a graphic shows: the one with which the matchday started. */
	protected List<TeamStanding> shownStandings(Matchday matchday, UUID groupId) {
		return standingsService.standingsBefore(matchday, groupId);
	}

	private static String groupName(SeasonPhase phase, UUID groupId) {
		return phase.getGroups().stream().filter(group -> group.getId().equals(groupId)).findFirst()
				.orElseThrow(() -> new EntityNotFoundException("SeasonPhaseGroup", groupId)).getName();
	}

	private MatchGraphicRow buildMatchRow(Match match, Map<UUID, Integer> seedMap,
	                                      Map<UUID, TeamStanding> standingMap,
	                                      Map<UUID, SeasonTeam> seasonTeamMap, String groupName) {
		var home = match.getHomeTeam();
		var away = match.getAwayTeam();
		var homeSt = seasonTeamMap.get(home.getId());
		var awaySt = seasonTeamMap.get(away.getId());
		var season = match.getMatchday().getSeason();
		var rankedHome = season.activeTeam(home).getId();
		var rankedAway = season.activeTeam(away).getId();

		return new MatchGraphicRow(
				home.getName(), home.getShortName(),
				encodeLogoBase64(home, homeSt),
				homeSt != null ? homeSt.getEffectivePrimaryColor() : home.getPrimaryColor(),
				homeSt != null ? homeSt.getEffectiveSecondaryColor() : home.getSecondaryColor(),
				homeSt != null ? homeSt.getEffectiveAccentColor() : home.getAccentColor(),
				seedMap.getOrDefault(rankedHome, 0),
				formatRecord(standingMap.get(rankedHome)),
				away.getName(), away.getShortName(),
				encodeLogoBase64(away, awaySt),
				awaySt != null ? awaySt.getEffectivePrimaryColor() : away.getPrimaryColor(),
				awaySt != null ? awaySt.getEffectiveSecondaryColor() : away.getSecondaryColor(),
				awaySt != null ? awaySt.getEffectiveAccentColor() : away.getAccentColor(),
				seedMap.getOrDefault(rankedAway, 0),
				formatRecord(standingMap.get(rankedAway)),
				formatScheduledDateTime(match),
				match.getOfficialHomeScore(),
				match.getOfficialAwayScore(),
				match.getId(),
				groupName
		);
	}

	private String encodeLogoBase64(Team team, SeasonTeam seasonTeam) {
		String logoUrl = seasonTeam != null ? seasonTeam.getEffectiveLogoUrl() : team.getLogoUrl();
		if (logoUrl == null) {
			return null;
		}
		return encodeCardBase64(logoUrl);
	}

	private String formatRecord(TeamStanding standing) {
		if (standing == null) {
			return null;
		}
		return standing.getWins() + "-" + standing.getLosses() + "-" + standing.getDraws();
	}

	private Instant getEarliestDateTime(Match match) {
		return match.getRaces().stream()
				.map(Race::getDateTime)
				.filter(Objects::nonNull)
				.min(Instant::compareTo)
				.orElse(null);
	}

	private String formatScheduledDateTime(Match match) {
		var earliest = getEarliestDateTime(match);
		if (earliest == null) {
			return null;
		}
		return earliest.atZone(LONDON_ZONE).format(SCHEDULE_FORMAT);
	}

	protected String renderTemplate(Context ctx) throws IOException {
		Path customTemplate = uploadDir.resolve(getTemplateFileName());
		if (Files.exists(customTemplate)) {
			String template = Files.readString(customTemplate);
			return processStringTemplate(template, ctx);
		}
		return templateEngine.process(getDefaultTemplatePath(), ctx);
	}

	protected byte[] renderToBytes(String html) throws IOException {
		Path tempFile = Files.createTempFile("matchday-graphic-", ".png");
		try {
			renderScreenshot(html, tempFile);
			return Files.readAllBytes(tempFile);
		} finally {
			Files.deleteIfExists(tempFile);
		}
	}

	/** Renders a 4:5 portrait from its own classpath template; custom landscape templates never apply to it. */
	protected byte[] renderPortrait(String templatePath, Context ctx) throws IOException {
		String html = templateEngine.process(templatePath, ctx);
		Path tempFile = Files.createTempFile("matchday-portrait-", ".png");
		try {
			renderPortraitScreenshot(html, tempFile);
			return Files.readAllBytes(tempFile);
		} finally {
			Files.deleteIfExists(tempFile);
		}
	}

	public String loadTemplate() throws IOException {
		Path customTemplate = uploadDir.resolve(getTemplateFileName());
		if (Files.exists(customTemplate)) {
			return Files.readString(customTemplate);
		}
		return loadDefaultTemplate();
	}

	public String loadDefaultTemplate() throws IOException {
		var resource = new ClassPathResource("templates/" + getDefaultTemplatePath() + ".html");
		try (var is = resource.getInputStream()) {
			return new String(is.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	public void saveTemplate(String content) throws IOException {
		Files.createDirectories(uploadDir);
		Files.writeString(uploadDir.resolve(getTemplateFileName()), content);
		log.info("Saved custom {} template", getTemplateFileName());
	}

	public void resetTemplate() throws IOException {
		Files.deleteIfExists(uploadDir.resolve(getTemplateFileName()));
		log.info("Reset {} template to default", getTemplateFileName());
	}

	public boolean hasCustomTemplate() {
		return Files.exists(uploadDir.resolve(getTemplateFileName()));
	}

	@Override
	public String customTemplateFile() {
		return getTemplateFileName();
	}
}
