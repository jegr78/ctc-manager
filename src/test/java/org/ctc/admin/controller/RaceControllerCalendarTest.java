package org.ctc.admin.controller;

import org.ctc.racecast.RacecastResultService;
import java.util.Map;
import java.util.UUID;
import org.ctc.admin.dto.MatchPreviewPreFlightResult;
import org.ctc.admin.service.RaceGraphicService;
import org.ctc.dataimport.exception.AuthGoogleApiException;
import org.ctc.dataimport.exception.NotFoundGoogleApiException;
import org.ctc.dataimport.exception.PermissionGoogleApiException;
import org.ctc.dataimport.exception.TransientGoogleApiException;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.RaceAttachmentService;
import org.ctc.domain.service.RaceCalendarService;
import org.ctc.domain.service.RaceFormDataService;
import org.ctc.domain.service.RaceService;
import org.ctc.domain.service.RaceService.RaceDetailData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.ViewResolver;

import static org.hamcrest.Matchers.equalTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Tests for the RaceController calendar-event surface: POST /create-calendar-event
 * (typed-catch arms + IllegalStateException + happy path) and the GET model
 * attributes calendarAvailable / hasCalendarEvent / canCreateCalendarEvent.
 *
 * <p>GET tests use a standalone MockMvc with a noop view-resolver to exercise model
 * population without rendering the full race-detail template.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_race_calendar;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@ActiveProfiles("dev")
class RaceControllerCalendarTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private RaceService raceService;
	@MockitoBean
	private RaceFormDataService raceFormDataService;
	@MockitoBean
	private RaceCalendarService raceCalendarService;
	@MockitoBean
	private RaceAttachmentService raceAttachmentService;
	@MockitoBean
	private RaceGraphicService raceGraphicService;
	@MockitoBean
	private org.ctc.discord.service.DiscordPostService discordPostService;
	@MockitoBean
	private org.ctc.discord.service.DiscordGlobalConfigService discordGlobalConfigService;

	private MockMvc modelOnlyMockMvc;

	/** View-resolver that returns a noop View — populates model into request,
	 * never writes a response body, never invokes Thymeleaf. Lets the GET
	 * handler run end-to-end while skipping template rendering. */
	private static final ViewResolver NOOP_VIEW_RESOLVER = (viewName, locale) -> (View) (model, request, response) -> {};

	@BeforeEach
	void setupModelOnlyMockMvc() {
		when(discordPostService.canPostRaceResultToForum(any(), any()))
				.thenReturn(new MatchPreviewPreFlightResult(false, "No race results yet"));
		var controller = new RaceController(
				raceService, raceFormDataService, org.mockito.Mockito.mock(org.ctc.domain.service.MatchGroupService.class), raceCalendarService,
				raceAttachmentService, raceGraphicService,
				discordPostService, org.mockito.Mockito.mock(org.ctc.discord.service.DiscordPostListService.class), discordGlobalConfigService,
				org.mockito.Mockito.mock(RacecastResultService.class),
				org.mockito.Mockito.mock(org.ctc.admin.service.RacecastReviewService.class),
				org.mockito.Mockito.mock(org.ctc.admin.service.LiveResultPrefillService.class),
				org.mockito.Mockito.mock(org.ctc.admin.service.LiveLinkAdminService.class),
				org.mockito.Mockito.mock(org.ctc.admin.service.ManagerIdentity.class),
				org.mockito.Mockito.mock(org.ctc.admin.service.RecordedIncidentAdminService.class));
		modelOnlyMockMvc = MockMvcBuilders.standaloneSetup(controller)
				.setViewResolvers(NOOP_VIEW_RESOLVER)
				.build();
	}

	private Race homeAwayRace() {
		var home = new Team();
		home.setShortName("HOME");
		var away = new Team();
		away.setShortName("AWAY");
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setHomeTeamOverride(home);
		race.setAwayTeamOverride(away);
		return race;
	}

	private RaceDetailData detailData(boolean calendarAvailable, boolean hasCalendarEvent, boolean canCreateCalendarEvent) {
		var race = homeAwayRace();
        return new RaceDetailData(
				race, 0, 0, Map.of(), Map.of(),
				false, false, false, false,
				false, false, false,
				false, false,
				false, false, false,
				false, false,
				calendarAvailable, hasCalendarEvent, canCreateCalendarEvent,
				false, false, false, org.ctc.domain.service.RaceCarPresentation.from(race), org.ctc.domain.model.RacePenaltyTotals.calculate(0, 0, 0, 0));
	}

	@Test
	void givenCalendarAuthFailure_whenPostCreateCalendarEvent_thenRedirectsWithAuthBadge() throws Exception {
		// given
		var raceId = UUID.randomUUID();
		doThrow(new AuthGoogleApiException("auth failure", null))
				.when(raceCalendarService).createOrUpdateCalendarEvent(any(UUID.class));

		// when
		mockMvc.perform(post("/admin/races/" + raceId + "/create-calendar-event"))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/races/" + raceId))
				.andExpect(flash().attribute("errorMessage", equalTo("Authentication problem — re-link Google account")))
				.andExpect(flash().attribute("errorCategory", equalTo("AUTH")));
	}

	@Test
	void givenCalendarNotFound_whenPostCreateCalendarEvent_thenRedirectsWithNotFoundBadge() throws Exception {
		// given
		var raceId = UUID.randomUUID();
		doThrow(new NotFoundGoogleApiException("404 not found", null))
				.when(raceCalendarService).createOrUpdateCalendarEvent(any(UUID.class));

		// when
		mockMvc.perform(post("/admin/races/" + raceId + "/create-calendar-event"))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/races/" + raceId))
				.andExpect(flash().attribute("errorMessage", equalTo("Calendar not found — check the calendar ID configuration")))
				.andExpect(flash().attribute("errorCategory", equalTo("NOT_FOUND")));
	}

	@Test
	void givenCalendarPermissionDenied_whenPostCreateCalendarEvent_thenRedirectsWithPermissionBadge() throws Exception {
		// given
		var raceId = UUID.randomUUID();
		doThrow(new PermissionGoogleApiException("403 forbidden", null))
				.when(raceCalendarService).createOrUpdateCalendarEvent(any(UUID.class));

		// when
		mockMvc.perform(post("/admin/races/" + raceId + "/create-calendar-event"))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/races/" + raceId))
				.andExpect(flash().attribute("errorMessage", equalTo("Access denied — share the calendar with the service account")))
				.andExpect(flash().attribute("errorCategory", equalTo("PERMISSION")));
	}

	@Test
	void givenCalendarTransientFailure_whenPostCreateCalendarEvent_thenRedirectsWithTransientBadge() throws Exception {
		// given
		var raceId = UUID.randomUUID();
		doThrow(new TransientGoogleApiException("network error", null))
				.when(raceCalendarService).createOrUpdateCalendarEvent(any(UUID.class));

		// when
		mockMvc.perform(post("/admin/races/" + raceId + "/create-calendar-event"))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/races/" + raceId))
				.andExpect(flash().attribute("errorMessage", equalTo("Connection problem — retry")))
				.andExpect(flash().attribute("errorCategory", equalTo("TRANSIENT")));
	}

	@Test
	void givenCalendarIllegalState_whenPostCreateCalendarEvent_thenRedirectsWithPlainMessage() throws Exception {
		// given
		var raceId = UUID.randomUUID();
		doThrow(new IllegalStateException("Calendar API not configured"))
				.when(raceCalendarService).createOrUpdateCalendarEvent(any(UUID.class));

		// when
		mockMvc.perform(post("/admin/races/" + raceId + "/create-calendar-event"))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/races/" + raceId))
				.andExpect(flash().attribute("errorMessage", equalTo("Calendar: Calendar API not configured")))
				.andExpect(flash().attributeCount(1));
	}

	@Test
	void givenNoFailure_whenPostCreateCalendarEvent_thenRedirectsWithSuccess() throws Exception {
		// given
		var raceId = UUID.randomUUID();
		// when raceCalendarService.createOrUpdateCalendarEvent returns void without throwing

		// when
		mockMvc.perform(post("/admin/races/" + raceId + "/create-calendar-event"))
				// then
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/races/" + raceId))
				.andExpect(flash().attribute("successMessage", equalTo("Calendar event saved")));
	}

	@Test
	void givenCalendarAvailable_whenGetRaceDetail_thenModelHasCalendarAvailableTrue() throws Exception {
		// given
		var raceId = UUID.randomUUID();
		when(raceService.getRaceDetailData(raceId)).thenReturn(detailData(true, false, true));

		// when
		modelOnlyMockMvc.perform(get("/admin/races/" + raceId))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/race-detail"))
				.andExpect(model().attribute("calendarAvailable", true));
	}

	@Test
	void givenExistingCalendarEvent_whenGetRaceDetail_thenModelHasEventFlag() throws Exception {
		// given
		var raceId = UUID.randomUUID();
		when(raceService.getRaceDetailData(raceId)).thenReturn(detailData(true, true, false));

		// when
		modelOnlyMockMvc.perform(get("/admin/races/" + raceId))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/race-detail"))
				.andExpect(model().attribute("hasCalendarEvent", true));
	}

	@Test
	void givenCanCreateEvent_whenGetRaceDetail_thenModelHasCanCreateFlag() throws Exception {
		// given
		var raceId = UUID.randomUUID();
		when(raceService.getRaceDetailData(raceId)).thenReturn(detailData(true, false, true));

		// when
		modelOnlyMockMvc.perform(get("/admin/races/" + raceId))
				// then
				.andExpect(status().isOk())
				.andExpect(view().name("admin/race-detail"))
				.andExpect(model().attribute("canCreateCalendarEvent", true));
	}
}
