package org.ctc.racecast;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.ctc.TestHelper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
class RacecastSecurityIT {

    @Autowired MockMvc mvc;
    @Autowired RacecastKeyService keys;
    @Autowired TestHelper helper;

    @Test
    void givenNoBearer_whenCallingEvent_thenUnauthorizedJsonWithoutBasicChallenge() throws Exception {
        // when / then
        mvc.perform(get("/racecast/v1/event").param("ref", "match-x"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void givenNoBearer_whenListingEvents_thenUnauthorizedJsonWithoutTheList() throws Exception {
        // when / then
        mvc.perform(get("/racecast/v1/events"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(jsonPath("$.error").value("unauthorized"))
                .andExpect(jsonPath("$.events").doesNotExist());
    }

    @Test
    void givenIssuedKey_whenListingEvents_thenAnswerTheVersionedList() throws Exception {
        // given
        var key = keys.issue("Test-Profile Event List").key();

        // when / then
        mvc.perform(get("/racecast/v1/events").header(HttpHeaders.AUTHORIZATION, "Bearer " + key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.events").isArray());
    }

    @Test
    void givenNoBearer_whenFetchingAGraphic_thenUnauthorizedJsonInsteadOfThePng() throws Exception {
        // when / then
        mvc.perform(get("/racecast/v1/graphic/{draft}/1.png", java.util.UUID.randomUUID()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void givenRevokedKey_whenFetchingAGraphic_thenUnauthorizedJsonInsteadOfThePng() throws Exception {
        // given
        var issued = keys.issue("Test-Profile Old Graphic");
        keys.revoke(issued.id());

        // when / then
        mvc.perform(get("/racecast/v1/graphic/{draft}/1.png", java.util.UUID.randomUUID())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + issued.key()))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void givenIssuedKey_whenFetchingTheGraphicOfAnUnknownDraft_thenNotFoundAsVersionedJson() throws Exception {
        // given
        var key = keys.issue("Test-Profile Unknown Graphic").key();

        // when / then
        mvc.perform(get("/racecast/v1/graphic/{draft}/1.png", java.util.UUID.randomUUID())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.v").value(1));
    }

    @Test
    void givenNoBearer_whenFetchingAnOverlay_thenUnauthorizedJsonInsteadOfThePng() throws Exception {
        // when / then
        mvc.perform(get("/racecast/v1/overlay/{race}.png", java.util.UUID.randomUUID()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void givenNoBearer_whenFetchingABroadcastGraphic_thenUnauthorizedJsonInsteadOfThePng() throws Exception {
        // when / then
        mvc.perform(get("/racecast/v1/graphics/{race}/lineups.png", java.util.UUID.randomUUID()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void givenIssuedKey_whenFetchingTheOverlayOfARaceWithoutOne_thenNotFoundAsVersionedJson() throws Exception {
        // given
        var key = keys.issue("Test-Profile Missing Overlay").key();

        // when / then
        mvc.perform(get("/racecast/v1/overlay/{race}.png", java.util.UUID.randomUUID())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.v").value(1));
    }

    @Test
    void givenIssuedKey_whenCallingEvent_thenAnswerFromTheService() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcSecure");
        fixture.match().getRaces().add(fixture.race());
        var key = keys.issue("Test-Profile Secure").key();

        // when / then
        mvc.perform(get("/racecast/v1/event").param("ref", RacecastReference.match(fixture.match().getId()).value())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.races[0].race").value(fixture.race().getId().toString()));
    }

    @Test
    void givenIssuedKeyWithLowerCaseScheme_whenCallingEvent_thenAccepted() throws Exception {
        // given
        var key = keys.issue("Test-Profile Scheme").key();

        // when / then
        mvc.perform(get("/racecast/v1/event").param("ref", "match-00000000-0000-0000-0000-000000000001")
                        .header(HttpHeaders.AUTHORIZATION, "bearer " + key))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("unknown reference"));
    }

    @Test
    void givenIssuedKey_whenReferenceIsUnknown_thenNotFoundAsVersionedJson() throws Exception {
        // given
        var key = keys.issue("Test-Profile Unknown").key();

        // when / then
        mvc.perform(get("/racecast/v1/event").param("ref", "match-00000000-0000-0000-0000-000000000001")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.error").value("unknown reference"));
    }

    @Test
    void givenIssuedKey_whenReferenceIsMissing_thenBadRequestAsVersionedJson() throws Exception {
        // given
        var key = keys.issue("Test-Profile Missing").key();

        // when / then
        mvc.perform(get("/racecast/v1/event").header(HttpHeaders.AUTHORIZATION, "Bearer " + key))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.error").value("ref is required"));
    }

    @Test
    void givenRevokedKey_whenCallingEvent_thenUnauthorized() throws Exception {
        // given
        var issued = keys.issue("Test-Profile Old");
        keys.revoke(issued.id());

        // when / then
        mvc.perform(get("/racecast/v1/event").param("ref", "match-x")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + issued.key()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void givenAdminBasicCredentials_whenCallingEvent_thenUnauthorized() throws Exception {
        // when / then
        mvc.perform(get("/racecast/v1/event").param("ref", "match-x").with(httpBasic("test-admin", "test-password")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }

    @Test
    void givenRacecastKey_whenCallingAdmin_thenUnauthorized() throws Exception {
        // given
        var key = keys.issue("Test-Profile Admin").key();

        // when / then
        mvc.perform(get("/admin/racecast").header(HttpHeaders.AUTHORIZATION, "Bearer " + key))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void givenIssuedKey_whenPostingWithoutCsrfToken_thenCsrfDoesNotReject() throws Exception {
        // given
        var key = keys.issue("Test-Profile Post").key();

        // when / then
        mvc.perform(post("/racecast/v1/unknown").header(HttpHeaders.AUTHORIZATION, "Bearer " + key))
                .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser("test-manager")
    void givenAuthenticatedAdminWithoutCsrf_whenIssuingKey_thenRetainCsrfProtection() throws Exception {
        // when / then
        mvc.perform(post("/admin/racecast/keys").param("label", "Test-Profile Forged")).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser("test-manager")
    void givenAuthenticatedAdmin_whenIssuingKey_thenRedirectWithTheKeyShownOnce() throws Exception {
        // when / then
        mvc.perform(post("/admin/racecast/keys").param("label", "Test-Profile Issued").with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, "/admin/racecast"))
                .andExpect(result -> assertThat(result.getFlashMap().get("issuedKey"))
                        .as("the new key is handed to the next page exactly once")
                        .isInstanceOfSatisfying(RacecastKeyService.IssuedKey.class, issued -> {
                            assertThat(issued.label()).isEqualTo("Test-Profile Issued");
                            assertThat(keys.isAccepted(issued.key())).isTrue();
                        }));
    }

    @Test
    @WithMockUser("test-manager")
    void givenAuthenticatedAdmin_whenRevokingKey_thenRacecastIsRejected() throws Exception {
        // given
        var issued = keys.issue("Test-Profile Revoke Page");

        // when
        mvc.perform(post("/admin/racecast/keys/{id}/revoke", issued.id()).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, "/admin/racecast"));

        // then
        mvc.perform(get("/racecast/v1/event").param("ref", "match-x")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + issued.key()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser("test-manager")
    void givenAuthenticatedAdmin_whenIssuingBlankLabel_thenShowFieldErrorWithoutKey() throws Exception {
        // when / then
        mvc.perform(post("/admin/racecast/keys").param("label", " ").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(view().name("admin/racecast"))
                .andExpect(model().attributeHasFieldErrors("racecastKeyForm", "label"))
                .andExpect(model().attributeDoesNotExist("issuedKey"))
                .andExpect(model().attribute("racecastServiceUrl", "http://localhost/racecast"));
    }

    @Test
    @WithMockUser("test-manager")
    void givenAuthenticatedAdmin_whenOpeningPage_thenShowThisInstallationsServiceUrlToCopy() throws Exception {
        // when / then
        mvc.perform(get("https://manager.example.test:443/admin/racecast"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "value=\"https://manager.example.test/racecast\"")));
    }
}
