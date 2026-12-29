package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.FileStorageService;
import org.ctc.domain.service.PersonInput;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.TeamSignupDecisionService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
class TeamSignupControllerIT {
    private static final String USER_ID = "123456789012345678";

    @Autowired MockMvc mvc;
    @Autowired TeamSignupDecisionService decisions;
    @Autowired TeamSignupRepository signups;
    @Autowired SeasonManagementService seasonService;
    @Autowired SeasonRepository seasons;
    @Autowired SeasonTeamRepository seasonTeams;
    @Autowired TeamRepository teams;
    @Autowired FileStorageService files;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    private final String suffix = UUID.randomUUID().toString().substring(0, 5);
    private Season season;

    @BeforeEach
    void createSeason() {
        season = seasonService.save(null, "Test Signup Page " + suffix, 2091, 1, "", false);
    }

    @AfterEach
    void removeData() {
        tx.executeWithoutResult(status -> {
            jdbc.update("delete from phase_teams where phase_id in (select id from season_phases where season_id = ?)", season.getId());
            signups.deleteAll(signups.findBySeasonId(season.getId()));
            signups.flush();
            seasons.findById(season.getId()).ifPresent(helper::deleteSeasonCascade);
            seasons.flush();
            var own = teams.findAll().stream().filter(team -> team.getName().contains(suffix)).toList();
            own.forEach(team -> files.deleteFolderAfterCommit("teams/" + team.getId()));
            teams.deleteAll(own.stream().filter(Team::isSubTeam).toList());
            teams.flush();
            teams.deleteAll(own.stream().filter(team -> !team.isSubTeam()).toList());
        });
    }

    @Test
    void givenSignupsOfOneSeason_whenFilteringTheList_thenTheyAreGroupedAndOtherSeasonsLeftOut() throws Exception {
        // given
        signup("Open");
        decisions.reject(signup("Rejected"), null);

        // when
        var own = page(get("/admin/signups").param("seasonId", season.getId().toString()));
        var all = page(get("/admin/signups").param("seasonId", ""));
        var other = page(get("/admin/signups").param("seasonId", UUID.randomUUID().toString()));

        // then
        assertThat(own.select("section h2").eachText()).containsExactly("Open (1)", "Approved (0)", "Rejected (1)");
        assertThat(own.select("[aria-labelledby=signups-Open] a").eachText()).containsExactly("Test Open " + suffix);
        assertThat(own.select("#seasonId option[selected]").val()).isEqualTo(season.getId().toString());
        assertThat(own.text()).doesNotContain("Test Manager");
        assertThat(all.text()).contains("Test Open " + suffix, "Test Rejected " + suffix);
        assertThat(other.select(".signup-list table")).isEmpty();
    }

    @Test
    void givenOpenSignupsOfOneSeason_whenRejectingAll_thenOnlyTheShownOnesAreSentAndTheListOfTheSeasonReturns() throws Exception {
        // given
        var first = signup("First");
        var second = signup("Second");

        // when
        var all = page(get("/admin/signups"));
        var own = page(get("/admin/signups").param("seasonId", season.getId().toString()));

        // then
        assertThat(all.select(".signup-reject-open")).as("offered for one season only").isEmpty();
        var form = own.select("form.signup-reject-open");
        assertThat(form.select("[name=signupIds]").val().split(",")).containsExactlyInAnyOrder(first.toString(), second.toString());
        assertThat(form.select("button").text()).isEqualTo("Reject all open (2)");

        // when
        mvc.perform(post(form.attr("action")).param("seasonId", form.select("[name=seasonId]").val())
                        .param("signupIds", form.select("[name=signupIds]").val()).param("reason", "flood"))
                .andExpect(redirectedUrl("/admin/signups?seasonId=" + season.getId())).andExpect(flash().attribute("successMessage", "Rejected 2 signups"));

        // then
        assertThat(signups.findBySeasonId(season.getId())).extracting(TeamSignup::getStatus).containsOnly(SignupStatus.REJECTED);
        assertThat(page(get("/admin/signups").param("seasonId", season.getId().toString())).select(".signup-reject-open")).isEmpty();
        mvc.perform(post("/admin/signups/reject-open").param("seasonId", season.getId().toString()))
                .andExpect(flash().attribute("successMessage", "Rejected 0 signups"));
    }

    @Test
    void givenRejectedSignupsOfOneSeason_whenDeletingAll_thenOnlyTheShownOnesAreDeletedAfterAWarning() throws Exception {
        // given
        var first = signup("First");
        var second = signup("Second");
        var open = signup("Open");
        decisions.reject(first, null);
        decisions.reject(second, null);

        // when
        var all = page(get("/admin/signups"));
        var form = page(get("/admin/signups").param("seasonId", season.getId().toString())).select("form.signup-delete-rejected");

        // then
        assertThat(all.select(".signup-delete-rejected")).as("offered for one season only").isEmpty();
        assertThat(form.select("[name=signupIds]")).as("one parameter, because the server limits their number").hasSize(1);
        assertThat(form.select("button").text()).isEqualTo("Delete all rejected (2)");
        assertThat(form.attr("data-confirm")).isEqualTo("Delete 2 rejected signups with their people and logos? This cannot be undone.");

        // when
        mvc.perform(post(form.attr("action")).param("seasonId", form.select("[name=seasonId]").val())
                        .param("signupIds", form.select("[name=signupIds]").val()))
                .andExpect(redirectedUrl("/admin/signups?seasonId=" + season.getId())).andExpect(flash().attribute("successMessage", "Deleted 2 signups"));

        // then
        assertThat(signups.findBySeasonId(season.getId())).extracting(TeamSignup::getId).containsExactly(open);
        assertThat(page(get("/admin/signups").param("seasonId", season.getId().toString())).select(".signup-delete-rejected")).isEmpty();
        mvc.perform(post("/admin/signups/delete-rejected").param("seasonId", season.getId().toString()))
                .andExpect(flash().attribute("successMessage", "Deleted 0 signups"));
    }

    @Test
    void givenSeasonThatIsNotOpen_whenAddingASignupWithOnlyItsNames_thenItsReviewPageConfirmsItAndCopesWithTheGaps() throws Exception {
        // given
        assertThat(page(get("/admin/signups").param("seasonId", season.getId().toString())).select(".toolbar a").attr("href"))
                .isEqualTo("/admin/signups/new?seasonId=" + season.getId());
        var empty = page(get("/admin/signups/new").param("seasonId", season.getId().toString()));
        assertThat(empty.select("#seasonId option[selected]").val()).isEqualTo(season.getId().toString());
        assertThat(empty.select("#submittedAt").attr("data-utc-time")).isNotBlank();
        assertThat(empty.select(".signup-person select option[selected]").eachText()).containsExactly("Manager", "Steward", "Broadcaster");

        // when
        var url = mvc.perform(entry().param("submittedAt", "2026-11-03T18:45").param("people[0].role", "MANAGER").param("people[0].name", " "))
                .andExpect(status().is3xxRedirection()).andExpect(flash().attribute("successMessage", "Signup added: EN" + suffix))
                .andReturn().getResponse().getRedirectedUrl();

        // then
        var stored = signups.findBySeasonId(season.getId()).getFirst();
        assertThat(url).isEqualTo("/admin/signups/" + stored.getId());
        assertThat(stored.getSubmittedAt()).isEqualTo("2026-11-03T18:45:00Z");
        var review = page(get(url));
        assertThat(review.select(".toolbar [data-utc-time]").attr("data-utc-time")).isEqualTo("2026-11-03T18:45:00Z");
        assertThat(review.select("#signup-people-hint").text()).isEqualTo("No people given. They can be added later on the season page.");
        assertThat(review.select(".signup-person")).isEmpty();

        // when
        mvc.perform(post(url + "/approve").param("teamChoice", "new").param("name", stored.getName()).param("shortName", stored.getShortName()))
                .andExpect(flash().attribute("successMessage", "Approved: EN" + suffix));

        // then
        assertThat(page(get(url)).select(".card h2").text()).isEqualTo("Approved");
    }

    @Test
    void givenRefusedEntry_whenTheFormReturns_thenItKeepsEverythingAndMarksTheField() throws Exception {
        // given
        String logo = "data:image/png;base64,AAAA";

        // when
        var page = page(entry().param("submittedAt", "2026-11-03T18:45").param("primaryColor", "#123456").param("logo", logo)
                .param("people[0].role", "MANAGER").param("people[2].role", "STEWARD").param("people[2].name", "Typed Person")
                .param("people[2].discordName", "typed.name").param("people[2].discordUserId", "12"));

        // then
        assertThat(page.select(".alert-error").text()).isEqualTo("Nothing was saved. Check the marked fields.");
        assertThat(page.select("#person-0-discordUserId-error").text()).isEqualTo("Discord user ID of person 1 must have 17 to 20 digits.");
        assertThat(page.select("[name='people[0].discordUserId']").attr("aria-invalid")).isEqualTo("true");
        assertThat(page.select("[name='people[0].name']").val()).isEqualTo("Typed Person");
        assertThat(page.select("[name='people[0].discordName']").val()).isEqualTo("typed.name");
        assertThat(page.select(".signup-person select option[selected]").eachText()).as("missing roles are offered again")
                .containsExactly("Steward", "Manager", "Broadcaster");
        assertThat(page.select("#seasonId option[selected]").val()).isEqualTo(season.getId().toString());
        assertThat(page.select("#submittedAt").attr("data-utc-time")).isEqualTo("2026-11-03T18:45:00Z");
        assertThat(page.select("#name").val()).isEqualTo("Test Entered " + suffix);
        assertThat(page.select("#primaryColor").val()).isEqualTo("#123456");
        assertThat(page.select("#logo").val()).isEqualTo(logo);

        // when
        var refusedLogo = page(entry().param("logo", logo));

        // then
        assertThat(refusedLogo.select("#logo-error").text()).isNotBlank();
        assertThat(refusedLogo.select("#logo").val()).as("a refused logo is not kept").isEmpty();
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenMissingSeasonOrUnreadableValues_whenAdding_thenTheFieldSaysSo() throws Exception {
        // when / then
        assertThat(page(entry("")).select("#seasonId-error").text()).isEqualTo("Choose a season.");
        assertThat(page(entry(UUID.randomUUID().toString())).select("#seasonId-error").text()).isEqualTo("This season no longer exists. Choose another one.");
        assertThat(page(entry("none")).select("#seasonId-error").text()).isEqualTo("Choose a season from the list.");
        var unreadable = page(entry().param("submittedAt", "yesterday").param("people[0].role", "OWNER"));
        assertThat(unreadable.select("#submittedAt-error").text()).isEqualTo("Enter a valid date and time.");
        assertThat(unreadable.select("#submittedAt").val()).isEqualTo("yesterday");
        assertThat(unreadable.select("#person-0-role-error").text()).isEqualTo("Choose a role from the list.");
        assertThat(page(get("/admin/signups/new")).select("#seasonId option[selected]")).isEmpty();
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenOversizedLogo_whenAnotherValueIsUnreadable_thenTheLogoIsNotSentBack() throws Exception {
        // when
        var page = page(entry().param("submittedAt", "yesterday").param("logo", "data:image/png;base64," + "A".repeat(4 * 1024 * 1024)));

        // then
        assertThat(page.select("#logo-error").text()).isEqualTo("The logo is larger than 2 MB.");
        assertThat(page.select("#submittedAt-error").text()).isEqualTo("Enter a valid date and time.");
        assertThat(page.select("#logo").val()).isEmpty();
        assertThat(page.select("#logoFile").hasAttr("disabled")).as("without the script no logo can be chosen").isTrue();
    }

    @Test
    void givenPersonBeyondEveryList_whenAddingOrApproving_thenTheRequestIsRejected() throws Exception {
        // when / then
        mvc.perform(entry().param("people[256].name", "Test")).andExpect(status().isBadRequest());
        mvc.perform(post("/admin/signups/" + signup("Known") + "/approve").param("people[256].name", "Test")).andExpect(status().isBadRequest());
    }

    private MockHttpServletRequestBuilder entry() {
        return entry(season.getId().toString());
    }

    private MockHttpServletRequestBuilder entry(String seasonId) {
        return post("/admin/signups").param("seasonId", seasonId).param("name", "Test Entered " + suffix).param("shortName", "EN" + suffix);
    }

    @Test
    void givenParentAndSubTeamWithTheShortName_whenReviewing_thenBothAreOfferedAndNoneIsChosen() throws Exception {
        // given
        var parent = helper.createTeam("Test Parent " + suffix, "O" + suffix);
        var sub = helper.createSubTeam("Test Sub " + suffix, "o" + suffix, parent);

        // when
        var page = page(get("/admin/signups/" + signup("Open")));

        // then
        assertThat(page.select("#teamChoice optgroup").first().select("option").eachAttr("value"))
                .containsExactly(parent.getId().toString(), sub.getId().toString());
        assertThat(page.select("#teamChoice option[selected]").eachAttr("value")).allMatch(String::isEmpty);
        assertThat(page.select("#teamChoice option[value=" + sub.getId() + "]")).as("listed once").hasSize(1);
        assertThat(page.select("#teamChoice option[value=" + sub.getId() + "]").text()).endsWith("(sub-team of O" + suffix + ")");
        assertThat(page.select("#parentTeamId option[value=" + sub.getId() + "]")).isEmpty();
    }

    @Test
    void givenUnknownTeam_whenReviewing_thenNewTeamIsSuggested() throws Exception {
        // when
        var page = page(get("/admin/signups/" + signup("Open")));

        // then
        assertThat(page.select("#teamChoice option[selected]").val()).isEqualTo("new");
        assertThat(page.select("#signup-matches")).isEmpty();
        assertThat(page.select("#teamChoice").attr("aria-describedby")).doesNotContain("signup-matches");
        assertThat(page.select("#name").val()).isEqualTo("Test Open " + suffix);
        assertThat(page.select(".signup-person")).hasSize(2);
        assertThat(page.select("label[for='people0.discordUserId']").text()).isEqualTo("Discord user ID of person 1");
    }

    @Test
    void givenRefusedApproval_whenTheFormReturns_thenItKeepsWhatWasTypedAndMarksTheField() throws Exception {
        // given
        var parent = helper.createTeam("Test Parent " + suffix, "P" + suffix);
        var id = signup("Open");

        // when
        var page = page(form("approve", id, "new", "12345").param("parentTeamId", parent.getId().toString())
                .param("useColors", "true").param("reason", "Typed reason"));

        // then
        assertThat(page.select("#name").val()).isEqualTo("Typed " + suffix);
        assertThat(page.select("#parentTeamId option[selected]").val()).isEqualTo(parent.getId().toString());
        assertThat(page.select("#useColors[checked]")).hasSize(1);
        assertThat(page.select("#reason").val()).isEqualTo("Typed reason");
        assertThat(page.getElementById("people0.name").val()).isEqualTo("Typed Person");
        assertThat(page.getElementById("people1.role").select("option[selected]").val()).isEqualTo("BROADCASTER");
        var userId = page.getElementById("people0.discordUserId");
        assertThat(userId.val()).isEqualTo("12345");
        assertThat(userId.attr("aria-invalid")).isEqualTo("true");
        assertThat(page.getElementById(userId.attr("aria-describedby")).text()).isEqualTo("Discord user ID of person 1 must have 17 to 20 digits.");
        assertThat(page.select("h1").text()).isEqualTo("Test Open " + suffix);
        assertThat(signups.findById(id).orElseThrow().getName()).isEqualTo("Test Open " + suffix);

        // when
        var unlinked = page(form("approve", id, "new", ""));

        // then
        assertThat(unlinked.select("#people-error").text()).isEqualTo("Enter the Discord user ID of at least one person, or clear the Discord names.");
        assertThat(unlinked.getElementById("people0.name").val()).isEqualTo("Typed Person");
        assertThat(statusOf(id)).isEqualTo(SignupStatus.OPEN);
    }

    @Test
    void givenNameOfAKnownTeam_whenApprovingAsNewTeamWithoutHavingSeenIt_thenItIsOfferedAndNewTeamNeedsAnotherChoice() throws Exception {
        // given
        var id = signup("Open");
        var opened = page(get("/admin/signups/" + id));
        assertThat(opened.select("#teamChoice option[selected]").val()).isEqualTo("new");
        var known = helper.createTeam("typed " + suffix, "K" + suffix);

        // when
        var first = page(form("approve", id, "new", "12345"));

        // then
        assertThat(first.select("#teamChoice-error").text()).isEqualTo("A known team has this name or short name. Choose it, or choose \"New team\" again.");
        assertThat(first.select("#teamChoice optgroup").first().select("option").eachAttr("value")).containsExactly(known.getId().toString());
        assertThat(first.select("#teamChoice option[selected]").eachAttr("value")).allMatch(String::isEmpty);
        assertThat(first.select("#teamChoice").attr("aria-describedby")).contains("signup-matches");
        assertThat(first.select("input[name=shownMatches]").eachAttr("value")).containsExactly(known.getId().toString());
        assertThat(first.getElementById("people0.name").val()).isEqualTo("Typed Person");

        // when
        var second = page(form("approve", id, "new", "12345").param("shownMatches", known.getId().toString()));

        // then
        assertThat(second.select("#teamChoice-error")).isEmpty();
        assertThat(second.select("#teamChoice option[selected]").val()).as("a confirmed choice stays").isEqualTo("new");

        // when / then
        mvc.perform(form("approve", id, "new", USER_ID).param("shownMatches", known.getId().toString()))
                .andExpect(flash().attribute("successMessage", "Approved: TY" + suffix));
        assertThat(teams.findAll()).filteredOn(team -> team.getName().equalsIgnoreCase("Typed " + suffix)).hasSize(2);
    }

    @Test
    void givenPageOpenedBeforeTheTeamExisted_whenApprovingUnchanged_thenTheTeamIsOfferedFirst() throws Exception {
        // given
        var id = signup("Open");
        var known = helper.createTeam("Test Open " + suffix, "K" + suffix);

        // when
        var page = page(form("approve", id, "new", USER_ID).with(request -> {
            request.setParameter("name", "Test Open " + suffix);
            return request;
        }));

        // then
        assertThat(page.select("input[name=shownMatches]").eachAttr("value")).containsExactly(known.getId().toString());
        assertThat(page.select("#teamChoice-error")).hasSize(1);
        assertThat(statusOf(id)).isEqualTo(SignupStatus.OPEN);
    }

    @Test
    void givenRefusalOfTheSeason_whenApproving_thenItsMessageIsShownAboveTheTypedForm() throws Exception {
        // given
        var known = helper.createTeam("Test Known " + suffix, "K" + suffix);
        seasonService.addTeamToSeason(season.getId(), known.getId());
        var place = seasonTeams.findBySeasonIdAndTeamId(season.getId(), known.getId()).orElseThrow();
        seasonService.savePeople(place.getId(), Collections.nCopies(199, new PersonInput(null, TeamRole.STEWARD, "Test Full", null)));
        var id = signup("Open");

        // when
        var page = page(form("approve", id, known.getId().toString(), USER_ID).param("useColors", "true"));

        // then
        assertThat(page.select(".alert-error").text()).contains("A team can have at most 200 people. Shorten the list on the season page first.");
        assertThat(page.select("#teamChoice option[selected]").val()).isEqualTo(known.getId().toString());
        assertThat(page.getElementById("people0.name").val()).isEqualTo("Typed Person");
        assertThat(seasonTeams.findById(place.getId()).orElseThrow().getPrimaryColor()).isNull();
    }

    @Test
    void givenValuesThatCannotBeRead_whenDeciding_thenTheFormReturnsAndNothingIsDecided() throws Exception {
        // given
        var id = signup("Open");

        // when / then
        for (var action : List.of("approve", "reject")) {
            var page = page(form(action, id, "new", USER_ID).param("parentTeamId", "none").with(request -> {
                request.setParameter("people[0].role", "BOSS");
                return request;
            }));
            assertThat(page.select("#parentTeamId-error").text()).isEqualTo("Choose a parent team from the list.");
            assertThat(page.getElementById(page.getElementById("people0.role").attr("aria-describedby")).text()).isEqualTo("Choose a role from the list.");
            assertThat(page.getElementById("people0.name").val()).isEqualTo("Typed Person");
        }
        assertThat(statusOf(id)).isEqualTo(SignupStatus.OPEN);
    }

    @Test
    void givenApprovedSignup_whenApprovingItAgain_thenTheDecisionIsShownWithAMessage() throws Exception {
        // given
        var id = signup("Open");
        var url = "/admin/signups/" + id;

        // when / then
        mvc.perform(form("approve", id, "new", USER_ID)).andExpect(redirectedUrl(url)).andExpect(flash().attribute("successMessage", "Approved: TY" + suffix));
        mvc.perform(form("approve", id, "new", USER_ID)).andExpect(redirectedUrl(url)).andExpect(flash().attribute("errorMessage", "This signup is already approved."));
        assertThat(teams.findAll()).filteredOn(team -> team.getName().equals("Typed " + suffix)).hasSize(1);
        var page = page(get(url));
        assertThat(page.select(".signup-review form")).as("an approved signup offers no decision").isEmpty();
        assertThat(page.select(".signup-facts").text()).contains("TY" + suffix + " · Typed " + suffix);

        // when
        jdbc.update("update team_signups set season_team_id = null where id = ?", id);

        // then
        assertThat(page(get(url)).select(".signup-facts").text()).contains("No longer in this season");
    }

    @Test
    void givenOpenSignup_whenRejectingReopeningAndDeleting_thenEveryStepIsConfirmed() throws Exception {
        // given
        var id = signup("Open");
        var url = "/admin/signups/" + id;

        // when / then
        var refused = page(form("reject", id, "", "").param("reason", "r".repeat(501)));
        assertThat(refused.select("#reason-error").text()).isEqualTo("The reason can have at most 500 characters.");
        assertThat(refused.select("#reason").val()).hasSize(501);
        mvc.perform(post(url + "/delete")).andExpect(redirectedUrl(url)).andExpect(flash().attribute("errorMessage", "Only a rejected signup can be deleted."));
        mvc.perform(form("reject", id, "", "").param("reason", "Too late")).andExpect(redirectedUrl(url)).andExpect(flash().attribute("successMessage", "Signup rejected"));
        assertThat(page(get(url)).select(".signup-reason").text()).isEqualTo("Too late");
        mvc.perform(post(url + "/reopen")).andExpect(redirectedUrl(url)).andExpect(flash().attribute("successMessage", "Signup reopened"));
        mvc.perform(post(url + "/reopen")).andExpect(redirectedUrl(url)).andExpect(flash().attribute("errorMessage", "Only a rejected signup can be reopened."));
        mvc.perform(form("reject", id, "", ""));
        mvc.perform(post(url + "/delete")).andExpect(redirectedUrl("/admin/signups")).andExpect(flash().attribute("successMessage", "Signup deleted"));
        mvc.perform(get(url)).andExpect(status().isNotFound());
    }

    @Test
    void givenOpenSignups_whenOpeningAdminPages_thenTheSidebarCountsThemExceptOnErrorPages() throws Exception {
        // given
        var id = signup("Open");
        var count = String.valueOf(decisions.openCount());

        // when / then
        for (var url : List.of("/admin/signups", "/admin/signups/" + id, "/admin/teams", "/admin/seasons", "/admin/seasons/" + season.getId() + "/edit",
                "/admin/drivers", "/admin/backup", "/admin/discord-config")) {
            assertThat(page(get(url)).select("#sidebar a[href=/admin/signups] .sidebar-count").text()).as(url).isEqualTo(count + " open");
        }
        assertThat(page(form("approve", id, "", "")).select(".sidebar-count").text()).as("refused form").isEqualTo(count + " open");
        var missing = mvc.perform(get("/admin/signups/" + UUID.randomUUID())).andExpect(status().isNotFound()).andReturn();
        assertThat(Jsoup.parse(missing.getResponse().getContentAsString()).select(".sidebar-count")).isEmpty();
    }

    private Document page(MockHttpServletRequestBuilder request) throws Exception {
        return Jsoup.parse(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private MockHttpServletRequestBuilder form(String action, UUID id, String teamChoice, String userId) {
        return post("/admin/signups/" + id + "/" + action).param("teamChoice", teamChoice).param("name", "Typed " + suffix).param("shortName", "TY" + suffix)
                .param("primaryColor", "#123456")
                .param("people[0].role", "MANAGER").param("people[0].name", "Typed Person").param("people[0].discordName", "test.manager").param("people[0].discordUserId", userId)
                .param("people[1].role", "BROADCASTER").param("people[1].name", "Test Steward").param("people[1].discordUserId", "");
    }

    private SignupStatus statusOf(UUID id) { return signups.findById(id).orElseThrow().getStatus(); }

    private UUID signup(String name) {
        var signup = new TeamSignup();
        signup.setSeason(season);
        signup.setName("Test " + name + " " + suffix);
        signup.setShortName(name.charAt(0) + suffix);
        signup.setSubmittedAt(Instant.now());
        signup.addPerson(TeamRole.MANAGER, "Test Manager", "test.manager");
        signup.addPerson(TeamRole.STEWARD, "Test Steward", null);
        return signups.save(signup).getId();
    }
}
