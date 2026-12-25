package org.ctc.admin.controller;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import org.ctc.CtcManagerApplication;
import org.ctc.TestHelper;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.PlayoffService;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@SpringBootTest(classes = CtcManagerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class LegOrderPagesIT {

	/** Enough undated legs for the database order and the shared order of random IDs to differ. */
	private static final int LEGS = 12;

	@Autowired private MockMvc mockMvc;
	@Autowired private TestHelper testHelper;
	@Autowired private RaceRepository raceRepository;
	@Autowired private PlayoffService playoffService;
	@Autowired private PlayoffMatchupRepository matchupRepository;
	@Autowired private EntityManager entityManager;

	private final String id = UUID.randomUUID().toString().substring(0, 8);

	@Test
	void givenUndatedLegs_whenMatchAndMatchdayPagesOpen_thenBothNumberThemInTheSharedLegOrder() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("T-LEG" + id);
		fixture.matchday().getPhase().setLegs(LEGS);
		for (int leg = 0; leg < LEGS; leg++) testHelper.createRace(fixture.matchday(), fixture.match());
		entityManager.flush();
		entityManager.clear();
		var expected = expected(raceRepository.findByMatchId(fixture.match().getId()));

		// when / then
		assertThat(raceLinks("/admin/matches/" + fixture.match().getId(), ".match-race-entry a.detail-link"))
				.as("match page").isEqualTo(expected);
		assertThat(raceLinks("/admin/matchdays/" + fixture.matchday().getId(), ".leg-row a.leg-link"))
				.as("matchday page").isEqualTo(expected);
	}

	@Test
	void givenUndatedPlayoffLegs_whenTheMatchupPageOpens_thenItNumbersThemInTheSharedLegOrder() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("T-LEP" + id);
		var playoffId = playoffService.createPlayoff(fixture.season().getId(), "Test Leg Order " + id, 2).getId();
		var matchup = matchupRepository.findByRoundPlayoffId(playoffId).getFirst();
		matchup.setTeam1(fixture.homeTeam());
		matchup.setTeam2(fixture.awayTeam());
		for (int leg = 0; leg < LEGS; leg++) {
			var race = new Race();
			race.setMatchday(fixture.matchday());
			race.setPlayoffMatchup(matchup);
			raceRepository.save(race);
		}
		entityManager.flush();
		entityManager.clear();

		// when
		var links = raceLinks("/admin/playoffs/matchup/" + matchup.getId(), "a[aria-label^=View race]");

		// then
		assertThat(links).as("playoff matchup page")
				.isEqualTo(expected(raceRepository.findByPlayoffMatchupId(matchup.getId())));
	}

	private static List<String> expected(List<Race> legs) {
		assertThat(legs).hasSizeGreaterThanOrEqualTo(LEGS);
		return TieBreakRule.ordered(legs).stream().map(leg -> "/admin/races/" + leg.getId()).toList();
	}

	private List<String> raceLinks(String page, String selector) throws Exception {
		return Jsoup.parse(mockMvc.perform(get(page)).andReturn().getResponse().getContentAsString())
				.select(selector).eachAttr("href");
	}
}
