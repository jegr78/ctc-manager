package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.ctc.discord.service.GuildMemberNames;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.SeasonManagementService;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
		"spring.datasource.url=jdbc:h2:mem:rosterrequestsecurity;DB_CLOSE_DELAY=-1",
		"spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
		"spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.locations=classpath:db/migration",
		"logging.config=classpath:logback-test.xml", "ctc.outbound.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("prod")
@Tag("integration")
class RosterRequestSecurityIT {

	private static final String PAGE = "/admin/roster-requests";
	private static final String ID = "/00000000-0000-0000-0000-000000000001";

	@Autowired private MockMvc mvc;
	@Autowired private SeasonManagementService seasons;
	@Autowired private TeamRepository teams;
	@Autowired private RosterRequestRepository requests;
	@MockitoBean private GuildMemberNames memberNames;

	@Test
	void givenAnonymousUser_whenReadingThePage_thenRequireAuthentication() throws Exception {
		// when / then
		mvc.perform(get(PAGE)).andExpect(status().isUnauthorized());
	}

	@ParameterizedTest
	@ValueSource(strings = {"/approve-selected", ID + "/approve", ID + "/reject", ID + "/close"})
	void givenAnonymousUserWithCsrf_whenPosting_thenRequireAuthentication(String path) throws Exception {
		// when / then
		mvc.perform(post(PAGE + path).with(csrf())).andExpect(status().isUnauthorized());
	}

	@ParameterizedTest
	@ValueSource(strings = {"/approve-selected", ID + "/approve", ID + "/reject", ID + "/close"})
	@WithMockUser("test-manager")
	void givenAuthenticatedManagerWithoutCsrf_whenPosting_thenForbidden(String path) throws Exception {
		// when / then
		mvc.perform(post(PAGE + path)).andExpect(status().isForbidden());
	}

	@Test
	@WithMockUser("test-manager")
	void givenAuthenticatedManager_whenRejecting_thenTheSenderIsNamedAndTheDecisionCarriesTheManager() throws Exception {
		// given
		var request = request();
		when(memberNames.of(List.of("300000000000000031"))).thenReturn(Map.of("300000000000000031", "Test <Manager>"));
		var page = Jsoup.parse(mvc.perform(get(PAGE).param("seasonId", "")).andExpect(status().isOk())
				.andExpect(view().name("admin/roster-requests")).andReturn().getResponse().getContentAsString());
		assertThat(page.getElementById("request-" + request).text()).contains("UTC by Test <Manager>");
		var form = page.getElementById("request-" + request).select("form").first();

		// when
		mvc.perform(post(PAGE + "/" + request + "/reject").with(csrf()).param("token", form.select("[name=token]").val())
				.param("generation", form.select("[name=generation]").val()).param("reason", "Test reason")).andExpect(status().is3xxRedirection());

		// then
		var stored = requests.findById(request).orElseThrow();
		assertThat(stored.getStatus()).isEqualTo(RosterRequestStatus.REJECTED);
		assertThat(stored.getDecidedBy()).isEqualTo("test-manager");
	}

	private UUID request() {
		var request = new RosterRequest();
		request.setSeason(seasons.save(null, "Test Roster Security", 2091, 1, "", false));
		request.setTeam(teams.save(new Team("Test Roster Security", "TRS")));
		request.setKind(RosterRequestKind.ADD);
		request.setPsnId("Test_New");
		request.setBatchId(UUID.randomUUID());
		request.setChannelId("200000000000000031");
		request.setSubmittedBy("300000000000000031");
		request.setSubmittedAt(Instant.parse("2027-02-01T18:00:00Z"));
		return requests.save(request).getId();
	}
}
