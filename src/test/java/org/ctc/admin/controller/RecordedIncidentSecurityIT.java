package org.ctc.admin.controller;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
        "spring.datasource.url=jdbc:h2:mem:recordedincidentsecurity;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.locations=classpath:db/migration",
        "logging.config=classpath:logback-test.xml", "ctc.outbound.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles(value = "prod", inheritProfiles = false)
@Tag("integration")
class RecordedIncidentSecurityIT {

    private static final String ID = "00000000-0000-0000-0000-000000000001";

    @Autowired MockMvc mvc;

    @ParameterizedTest
    @ValueSource(strings = {"/admin/races/" + ID + "/recorded-incidents/new", "/admin/recorded-incidents/" + ID + "/edit", "/admin/import/incidents"})
    void givenNoLogin_whenReading_thenUnauthorized(String path) throws Exception {
        // when / then
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/races/" + ID + "/recorded-incidents", "/admin/recorded-incidents/" + ID, "/admin/recorded-incidents/" + ID + "/delete",
            "/admin/import/incidents/preview", "/admin/import/incidents/save"})
    void givenNoLogin_whenWriting_thenUnauthorized(String path) throws Exception {
        // when / then
        mvc.perform(post(path).with(csrf())).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/races/" + ID + "/recorded-incidents", "/admin/recorded-incidents/" + ID, "/admin/recorded-incidents/" + ID + "/delete",
            "/admin/import/incidents/preview", "/admin/import/incidents/save"})
    @WithMockUser("test-manager")
    void givenLoginWithoutToken_whenWriting_thenForbidden(String path) throws Exception {
        // when / then
        mvc.perform(post(path)).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser("test-manager")
    void givenLogin_whenOpeningTheImport_thenItIsShown() throws Exception {
        // when / then
        mvc.perform(get("/admin/import/incidents")).andExpect(status().isOk());
    }
}
