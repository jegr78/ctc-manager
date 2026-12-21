package org.ctc.live.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.live.LiveShareService;
import org.ctc.racecast.RacecastReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:racecastsecurity;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.locations=classpath:db/migration",
        "logging.config=classpath:logback-test.xml", "ctc.outbound.enabled=false",
        "spring.security.user.name=test-admin", "spring.security.user.password=test-password"})
@AutoConfigureMockMvc
@ActiveProfiles("prod")
@Tag("integration")
@Transactional
class LiveSecurityIT {

    @Autowired MockMvc mvc;
    @Autowired LiveShareService shares;
    @Autowired TestHelper helper;

    private String token() {
        var fixture = helper.createFullSeasonFixture("Test_LiveSecure" + UUID.randomUUID().toString().substring(0, 6));
        fixture.match().getRaces().add(fixture.race());
        return shares.issue(RacecastReference.match(fixture.match().getId()));
    }

    @Test
    void givenNoCredentials_whenGettingLivePage_then200() throws Exception {
        // given
        var token = token();

        // when
        var result = mvc.perform(get("/live/" + token))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();
        mvc.perform(get("/live/" + token + "/state.json")).andExpect(status().isOk());
        mvc.perform(get("/live/live.js")).andExpect(status().isOk());
        mvc.perform(get("/live/live.css")).andExpect(status().isOk());

        // then
        assertThat(result.getRequest().getSession(false)).as("the public page creates no session").isNull();
        assertThat(result.getResponse().getCookies()).as("the public page sets no cookie").isEmpty();
    }

    @Test
    void givenNoCredentials_whenPostingToLive_thenRejected() throws Exception {
        // given
        var token = token();

        // when
        var withoutToken = mvc.perform(post("/live/" + token)).andExpect(status().isForbidden()).andReturn();
        mvc.perform(post("/live/" + token).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put("/live/" + token + "/state.json").with(csrf())).andExpect(status().isForbidden());

        // then
        assertThat(withoutToken.getRequest().getSession(false)).as("a rejected request creates no session").isNull();
    }

    @Test
    void givenAdminCredentials_whenPostingToLive_thenStillRejected() throws Exception {
        // when / then
        mvc.perform(post("/live/" + token()).with(csrf()).with(httpBasic("test-admin", "test-password")))
                .andExpect(status().isForbidden());
    }

    @Test
    void givenNoCredentials_whenGettingAdmin_then401() throws Exception {
        // given
        var token = token();

        // when / then
        mvc.perform(get("/admin").header(HttpHeaders.REFERER, "/live/" + token)).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/live-links/match-x/issue")).andExpect(status().isUnauthorized());
        mvc.perform(get("/site/fonts/ConthraxSb.woff2")).andExpect(status().isUnauthorized());
    }

    @Test
    void givenNoCredentials_whenCallingRacecast_then401() throws Exception {
        // when / then
        mvc.perform(get("/racecast/v1/events")).andExpect(status().isUnauthorized());
    }

    @Test
    void givenNoCredentials_whenCheckingHealth_thenStillOpen() throws Exception {
        // when / then
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void givenUnknownToken_whenGettingLivePage_then404WithoutChallenge() throws Exception {
        // when / then
        mvc.perform(get("/live/" + "A".repeat(43)))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE));
        mvc.perform(get("/live/unknown/path"))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE));
    }

    @Test
    void givenOneForwardedClient_when121RequestsInAMinute_thenLiveAnswers429AndOtherPathsStayUnlimited() throws Exception {
        // given
        var flooding = "203.0.113.50";
        for (int i = 0; i < 120; i++) {
            mvc.perform(get("/live/live.css").header("X-Forwarded-For", flooding)).andExpect(status().isOk());
        }

        // when / then
        mvc.perform(get("/live/live.css").header("X-Forwarded-For", flooding)).andExpect(status().isTooManyRequests());
        mvc.perform(get("/live/live.css").header("X-Forwarded-For", "203.0.113.51")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health").header("X-Forwarded-For", flooding)).andExpect(status().isOk());
    }

    @Test
    void givenNoCredentials_whenIssuingLink_then401() throws Exception {
        // when / then
        mvc.perform(post("/admin/live-links/{ref}/issue", "match-" + UUID.randomUUID()).with(csrf()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser("test-manager")
    void givenAdminWithoutCsrf_whenIssuingLink_thenForbidden() throws Exception {
        // when / then
        mvc.perform(post("/admin/live-links/{ref}/issue", "match-" + UUID.randomUUID()))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser("test-manager")
    void givenAdmin_whenIssuingAndRevokingLink_thenPublicPageOpensAndCloses() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_LiveSecAdm" + UUID.randomUUID().toString().substring(0, 6));
        fixture.match().getRaces().add(fixture.race());
        var reference = RacecastReference.match(fixture.match().getId());

        // when
        mvc.perform(post("/admin/live-links/{ref}/issue", reference.value()).with(csrf()))
                .andExpect(status().is3xxRedirection());
        var path = shares.link(reference).orElseThrow();
        mvc.perform(get(path).with(anonymous())).andExpect(status().isOk());
        mvc.perform(post("/admin/live-links/{ref}/revoke", reference.value()).with(csrf()))
                .andExpect(status().is3xxRedirection());

        // then
        mvc.perform(get(path).with(anonymous())).andExpect(status().isNotFound());
    }
}
