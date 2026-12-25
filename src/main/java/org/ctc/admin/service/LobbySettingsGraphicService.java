package org.ctc.admin.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.StandingsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
@Service
public class LobbySettingsGraphicService extends AbstractGraphicService implements TemplateManageable {

	private static final String DEFAULT_TEMPLATE = "templates/admin/lobby-settings-render.html";
	private static final String CUSTOM_TEMPLATE_FILE = "lobby-settings-template.html";
	private static final String DASH = "—";

	private final StandingsService standingsService;

	public LobbySettingsGraphicService(TemplateEngine templateEngine,
	                                   StandingsService standingsService,
	                                   @Value("${app.upload-dir:uploads}") String uploadDir) {
		super(templateEngine, uploadDir);
		this.standingsService = standingsService;
	}

    public org.ctc.domain.picks.RenderedPickGraphic renderPublication(Race race) throws IOException {
        return publicationGraphic(prepareContext(race), CUSTOM_TEMPLATE_FILE, loadDefaultTemplate(),
                org.ctc.domain.model.PickDisclosureField.lobby());
    }

	public String generateLobbySettings(Race race) throws IOException {
        var ctx = prepareContext(race);

		String html = renderTemplate(ctx);

		Path raceDir = uploadDir.resolve("races").resolve(race.getId().toString());
		Files.createDirectories(raceDir);
		Path outputFile = raceDir.resolve("lobby-settings.png");

		renderScreenshot(html, outputFile);

		log.info("Generated lobby settings graphic: {}", outputFile);
		return "/uploads/races/" + race.getId() + "/lobby-settings.png";
	}

    private Context prepareContext(Race race) throws IOException {
		if (race.getTrack() == null) {
			throw new IllegalStateException("Race has no track");
		}
		if (race.getSettings() == null || !race.hasAllSettings()) {
			throw new IllegalStateException("Race settings are incomplete");
		}

		var settings = race.getSettings();
		var season = race.getMatchday().getSeason();
        var profile = season.getLobbyRulesProfile();
        org.ctc.domain.service.LobbyRulesPolicy.requireCurrent(season, profile, settings.getStartType(), settings.getSlipstream());
        org.ctc.domain.service.RaceTyrePolicy.require(season, race.getCarPoolEntry(), race.getCar(), org.ctc.domain.model.RaceSettingsValues.from(settings));
		Team home = race.getHomeTeam();
		Team away = race.getAwayTeam();

		WeatherDisplay weather = parseWeather(settings.getWeather());

		Map<String, Object> v = new HashMap<>();
		v.put("roomMode", season.getRaceDistanceUnit().getRoomMode());
		v.put("roomName", buildRoomName(season.getYear(), race.getMatchday().getLabel(), home, away));
		v.put("track", race.getTrack().getName());
        v.put("categoryFilter", org.ctc.domain.service.RaceCarPresentation.lobbyCategory(race.getCar()));
		boolean timed = season.getRaceDistanceUnit() == org.ctc.domain.model.RaceDistanceUnit.MINUTES;
		v.put("laps", timed ? DASH : settings.getNumberOfLaps());
		v.put("timeLimit", timed ? season.getRaceDistanceUnit().display(settings.getNumberOfLaps()) : DASH);
        v.put("lobbyRulesProfile", profile.getLabel());
        v.put("startType", settings.getStartType().getLabel());
        v.put("slipstream", settings.getSlipstream().getLabel());
        v.put("flagRules", profile.getFlagRules());
        v.put("qualifyingMinutes", profile.getQualifyingMinutes());
        v.put("qualifierSlipstream", profile.getQualifierSlipstream());
		v.put("weatherMethod", weather.weatherMethod());
		v.put("weather", weather.presetWeather());
		v.put("customWeather", weather.customWeather());
		v.put("timeOfDay", settings.getTimeOfDay());
		v.put("timeSpeed", settings.getTimeProgressionDisplay());
        v.put("equalConditionsMode", settings.getTimeProgressionMode() == org.ctc.domain.model.TimeProgressionMode.EQUAL_CONDITIONS ? "On" : "Off");
		v.put("tyreWear", settings.getTyreWearMultiplier() + "×");
		v.put("fuelRate", settings.getFuelConsumptionMultiplier() + "×");
		v.put("refuelSpeed", settings.getRefuelingSpeed() + " Litre/sec");
		v.put("initialFuel", settings.getInitialFuel());
		v.put("minPitStops", settings.getNumberOfRequiredPitStops());
		v.put("usableTyres", settings.getAvailableTyres());
        v.put("tyreFamily", org.ctc.domain.model.PickTyreText.read(settings.getAvailableTyres(), false)
                .filter(tyres -> !tyres.isEmpty()).map(tyres -> tyres.iterator().next().getFamily().getLabel()).orElse(DASH));
		v.put("requiredTyre", settings.getMandatoryTyres());

		var ctx = new Context();
		ctx.setVariable("fontBase64", encodeClasspathResource(FONT_CLASSPATH, "font/woff2"));
		ctx.setVariable("ctcLogoBase64", encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"));
		ctx.setVariable("seasonYear", String.valueOf(season.getYear()));
		ctx.setVariable("seasonName", season.title());
		ctx.setVariable("matchdayName", race.getMatchday().getLabel());
		ctx.setVariable("matchdayContext", matchdayContext(race, standingsService.groupNameOf(race)));
		ctx.setVariable("v", v);

        return ctx;
    }

	static WeatherDisplay parseWeather(String raw) {
		String trimmed = raw == null ? "" : raw.trim();
		if (trimmed.isEmpty()) {
			return new WeatherDisplay("Preset Weather", DASH, DASH);
		}
		if (trimmed.startsWith("Preset")) {
			String code = trimmed.substring("Preset".length()).trim();
			return new WeatherDisplay("Preset Weather", code.isEmpty() ? DASH : code, DASH);
		}
		if (trimmed.startsWith("Custom")) {
			String slots = trimmed.substring("Custom".length()).trim();
			return new WeatherDisplay("Custom Weather", DASH, slots.isEmpty() ? DASH : slots);
		}
		return new WeatherDisplay("Preset Weather", trimmed, DASH);
	}

	static String buildRoomName(int year, String matchday, Team home, Team away) {
		String name = "CTC – " + year + " – " + matchday;
		if (home != null && away != null) {
			name += " – " + home.getShortName() + " vs. " + away.getShortName();
		}
		return name;
	}

	record WeatherDisplay(String weatherMethod, String presetWeather, String customWeather) {
	}

	private String renderTemplate(Context ctx) throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			return processStringTemplate(Files.readString(customTemplate), ctx);
		}
		return templateEngine.process("admin/lobby-settings-render", ctx);
	}

	public String loadTemplate() throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			return Files.readString(customTemplate);
		}
		return loadDefaultTemplate();
	}

	public String loadDefaultTemplate() throws IOException {
		var resource = new ClassPathResource(DEFAULT_TEMPLATE);
		try (var is = resource.getInputStream()) {
			return new String(is.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	public void saveTemplate(String content) throws IOException {
		Files.createDirectories(uploadDir);
		Files.writeString(uploadDir.resolve(CUSTOM_TEMPLATE_FILE), content);
		log.info("Saved custom lobby settings template");
	}

	public void resetTemplate() throws IOException {
		Files.deleteIfExists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
		log.info("Reset lobby settings template to default");
	}

	public boolean hasCustomTemplate() {
		return Files.exists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
	}

	@Override
	public String customTemplateFile() {
		return CUSTOM_TEMPLATE_FILE;
	}
}
