package org.ctc.admin.controller;

import java.util.UUID;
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

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:socialsharesecurity;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.locations=classpath:db/migration",
        "logging.config=classpath:logback-test.xml", "ctc.outbound.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("prod")
@Tag("integration")
class SocialShareSecurityIT {
    @Autowired MockMvc mvc;

    @ParameterizedTest
    @ValueSource(strings = {"/admin/matchdays/{id}/social/pairings.png?format=portrait",
            "/admin/matchdays/{id}/social/results.png?format=portrait",
            "/admin/matchdays/{id}/matches/{id}/social/match-results.png?format=portrait",
            "/admin/standings/{id}/social/standings.png?format=portrait",
            "/admin/tools/power-rankings/social/preview.png?year=2026&number=1&teamIds={id}&format=portrait",
            "/admin/signups/members?query=test",
            "/admin/signups/new"})
    void givenAnonymousUser_whenRequestingPreview_thenRequireAuthentication(String route) throws Exception {
        // when / then
        mvc.perform(get(path(route))).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/matchdays/{id}/download-pairings?format=portrait",
            "/admin/matchdays/{id}/download-results?format=portrait",
            "/admin/matchdays/{id}/matches/{id}/download-match-results?format=portrait",
            "/admin/standings/{id}/download-social?format=portrait",
            "/admin/tools/power-rankings/social?year=2026&number=1&teamIds={id}",
            "/admin/tools/power-rankings/social/download?year=2026&number=1&teamIds={id}&format=portrait",
            "/admin/signups"})
    @WithMockUser("test-manager")
    void givenAuthenticatedDownloadWithoutCsrf_whenPosting_thenRejectIt(String route) throws Exception {
        // when / then
        mvc.perform(post(path(route))).andExpect(status().isForbidden());
    }

    @Test
    void givenAnonymousUserWithToken_whenAddingASignup_thenRequireAuthentication() throws Exception {
        // when / then
        mvc.perform(post("/admin/signups").with(csrf())).andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser("test-manager")
    void givenLoginAndToken_whenAddingASignup_thenTheFormAnswers() throws Exception {
        // when / then
        mvc.perform(get("/admin/signups/new")).andExpect(status().isOk());
        mvc.perform(post("/admin/signups").with(csrf()).param("name", "Test Team").param("shortName", "TST"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Choose a season.")));
    }

    String path(String route) { return route.replace("{id}", UUID.randomUUID().toString()); }
}
