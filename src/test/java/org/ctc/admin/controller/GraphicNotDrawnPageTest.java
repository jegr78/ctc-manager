package org.ctc.admin.controller;

import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.exception.GraphicRenderException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.stubbing.Answer;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class GraphicNotDrawnPageTest {

	private static final String MESSAGE = "The browser could not draw the graphic. Try again.";
	private static final String ID = UUID.randomUUID().toString();
	/** Methods that draw or store graphics declare an IOException. */
	private static final Answer<Object> NOTHING_IS_DRAWN = call -> {
		if (List.of(call.getMethod().getExceptionTypes()).contains(IOException.class)) throw new GraphicRenderException(MESSAGE, null);
		return RETURNS_DEEP_STUBS.answer(call);
	};

	@ParameterizedTest
	@CsvSource({
			"MatchdayController, POST, /admin/matchdays/{id}/download-overview",
			"MatchdayController, POST, /admin/matchdays/{id}/download-schedule",
			"MatchdayController, POST, /admin/matchdays/{id}/download-results?format=landscape",
			"MatchdayController, POST, /admin/matchdays/{id}/matches/{id}/download-match-results",
			"PlayoffController, POST, /admin/playoffs/round/{id}/download-overview",
			"PlayoffController, POST, /admin/playoffs/round/{id}/download-schedule",
			"PlayoffController, POST, /admin/playoffs/round/{id}/download-results",
			"StandingsController, POST, /admin/standings/{id}/download-social?format=portrait",
			"PowerRankingsController, POST, /admin/tools/power-rankings/download?seasonId={id}&stand={id}&teamIds={id}",
			"PowerRankingsController, POST, /admin/tools/power-rankings/social/download?seasonId={id}&stand={id}&teamIds={id}&format=portrait",
			"TeamCardController, GET, /admin/tools/team-cards/matchday/{id}/{id}",
			"TeamCardController, GET, /admin/tools/team-cards/matchday/{id}/download-all?seasonId={id}",
			"InfoGraphicController, POST, /admin/info-graphics/preview?seasonId={id}&titleLine1=Test&bullets=One",
			"InfoGraphicController, GET, /admin/info-graphics/{id}/image.png",
	})
	void givenBrowserThatDrawsNothing_whenDownloading_thenThePageNamesTheGraphic(String controller, HttpMethod method, String url) throws Exception {
		// given
		var mvc = MockMvcBuilders.standaloneSetup(controllerWithoutBrowser(controller))
				.setControllerAdvice(new GlobalExceptionHandler(mock(Environment.class))).build();

		// when / then
		mvc.perform(request(method, url.replace("{id}", ID)))
				.andExpect(status().isServiceUnavailable())
				.andExpect(view().name("admin/error"))
				.andExpect(model().attribute("error", "Graphic not drawn"))
				.andExpect(model().attribute("message", MESSAGE));
	}

	private static Object controllerWithoutBrowser(String name) throws Exception {
		var constructor = Class.forName(GraphicNotDrawnPageTest.class.getPackageName() + "." + name).getConstructors()[0];
		return constructor.newInstance(Arrays.stream(constructor.getParameterTypes())
				.map(type -> type == String.class ? "uploads" : mock(type, NOTHING_IS_DRAWN)).toArray());
	}
}
