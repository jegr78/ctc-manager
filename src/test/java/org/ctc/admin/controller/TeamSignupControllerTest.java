package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.ctc.admin.dto.SignupTeamOptions;
import org.ctc.discord.exception.DiscordApiExceptionMapper;
import org.ctc.discord.exception.DiscordDisabledException;
import org.ctc.discord.service.GuildMemberSearch;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.TeamSignupDecisionService;
import org.ctc.domain.service.TeamSignupService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;

class TeamSignupControllerTest {
    private final TeamSignupDecisionService decisions = mock(TeamSignupDecisionService.class);
    private final GuildMemberSearch members = mock(GuildMemberSearch.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TeamSignupController(decisions, mock(TeamSignupService.class), mock(SeasonManagementService.class), members)).build();
    private final UUID id = UUID.randomUUID();

    @Test
    void givenOverlookedMatchThatIsGoneAgain_whenApproving_thenTheRefusalIsShown() throws Exception {
        // when
        var errors = errorsOfRefusedApproval(TeamSignupDecisionService.OVERLOOKED_MATCH, List.of());

        // then
        assertThat(errors).extracting(FieldError::getField, FieldError::getDefaultMessage)
                .containsExactly(tuple("teamChoice", TeamSignupDecisionService.OVERLOOKED_MATCH));
    }

    @Test
    void givenOverlookedMatchThatIsStillThere_whenApproving_thenTheChoiceIsMarkedOnce() throws Exception {
        // given
        var match = new Team("Test Known", "TK");
        match.setId(UUID.randomUUID());

        // when
        var errors = errorsOfRefusedApproval("Worded differently", List.of(match));

        // then
        assertThat(errors).extracting(FieldError::getDefaultMessage).containsExactly(TeamSignupDecisionService.OVERLOOKED_MATCH);
        assertThat(errors.getFirst().getRejectedValue()).as("the choice is cleared").isEqualTo("");
    }

    @Test
    void givenDisabledOutbound_whenSearchingMembers_thenTheAnswerNamesIt() throws Exception {
        // given
        when(members.search("test")).thenThrow(new DiscordDisabledException(null));

        // when / then
        mvc.perform(get("/admin/signups/members").param("query", "test")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.members").isEmpty()).andExpect(jsonPath("$.message").value(DiscordApiExceptionMapper.DISABLED_MESSAGE));
    }

    private List<FieldError> errorsOfRefusedApproval(String message, List<Team> matches) throws Exception {
        when(decisions.find(id)).thenReturn(new TeamSignup());
        when(decisions.approve(any(), any()))
                .thenThrow(new SignupRejectedException(SignupRejectedException.Reason.OVERLOOKED_MATCH, "teamChoice", message));
        when(decisions.teamOptions(any(), any())).thenReturn(SignupTeamOptions.of(matches, matches));
        var model = Objects.requireNonNull(mvc.perform(post("/admin/signups/{id}/approve", id).param("teamChoice", "new"))
                .andExpect(status().isOk()).andReturn().getModelAndView()).getModel();
        return ((BindingResult) model.get(BindingResult.MODEL_KEY_PREFIX + "reviewForm")).getFieldErrors();
    }
}
