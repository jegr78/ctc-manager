package org.ctc.signup.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** Without the security chain of production the application itself keeps the admin pages out of the public answers. */
@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
class SignupDevProfileIT {

    @Autowired MockMvc mvc;
    @Autowired SeasonRepository seasons;

    @ParameterizedTest
    @CsvSource({"GET,/signup,405", "PUT,/signup/state,405", "GET,/signup/other,404", "GET,/signup/,404", "GET,/%73ignup,405", "GET,/%73ignup/other,404"})
    void givenOtherRequestBelowSignup_whenSending_thenJsonInsteadOfTheAdminPage(String method, String path, int status) throws Exception {
        // when
        var response = mvc.perform(request(HttpMethod.valueOf(method), URI.create(path)).accept(MediaType.TEXT_HTML, MediaType.ALL)).andReturn().getResponse();

        // then
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentAsString()).startsWith("{\"message\":\"").doesNotContain("admin", "Exception");
    }

    @Test
    void givenAdminPageWithLazyData_whenOpening_thenItIsStillRendered() throws Exception {
        // given
        String page = mvc.perform(get("/admin/seasons/{id}", seasons.findByActiveTrue().orElseThrow().getId())).andReturn().getResponse().getRedirectedUrl();

        // when / then
        mvc.perform(get(page)).andExpect(status().isOk());
    }
}
