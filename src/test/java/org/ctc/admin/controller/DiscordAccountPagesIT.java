package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordRestClient.GuildMember;
import org.ctc.discord.DiscordRestClient.ListedMember;
import org.ctc.discord.DiscordRestClient.MemberUser;
import org.ctc.discord.exception.DiscordAuthException;
import org.ctc.discord.exception.DiscordNotFoundException;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.DriverAccountService;
import org.ctc.domain.service.DriverService;
import org.ctc.domain.service.LineupSubmissionService;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_discord_accounts;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@AutoConfigureMockMvc
@Tag("integration")
class DiscordAccountPagesIT {
    private static final String GUILD = "100000000000000061";
    private static final String ROLE = "400000000000000061";

    @MockitoBean DiscordRestClient discord;
    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired DriverRepository drivers;
    @Autowired DriverService driverService;
    @Autowired RosterRequestRepository requests;
    @Autowired LineupSubmissionService lineups;
    @Autowired PickSessionEpoch epoch;
    @Autowired DriverAccountService accounts;

    private final String id = UUID.randomUUID().toString().substring(0, 6);
    private final String account = "3" + String.format("%017d", Math.abs(UUID.randomUUID().getMostSignificantBits() % 100_000_000_000_000_000L));
    private Season season;
    private Team main;
    private Team rival;
    private Driver driver;

    @BeforeEach
    void createActiveSeason() throws Exception {
        jdbc.update("update discord_global_config set guild_id = ?", GUILD);
        jdbc.update("update seasons set active = false");
        tx.executeWithoutResult(status -> {
            season = helper.createSeason("Test_Accounts_" + id);
            main = helper.createTeam("Test Accounts Main " + id, "TAM" + id);
            rival = helper.createTeam("Test Accounts Rival " + id, "TAR" + id);
            main.setDiscordRoleId(ROLE);
            teams.save(main);
            List.of(main, rival).forEach(season::addTeam);
            season.setActive(true);
            season = seasons.saveAndFlush(season);
            driver = helper.createDriver("TAM" + id + "_Falken" + id, "Test Falken");
        });
        when(discord.fetchMemberRoleIds(any(), any())).thenReturn(Set.of(ROLE));
        when(discord.fetchGuildMember(any(), any())).thenThrow(new DiscordNotFoundException("gone", null, 10007));
        members(member(account, "falken" + id, ROLE));
    }

    @Test
    void givenDriverInARoster_whenOpeningHisPage_thenTheSuggestionIsFilledInAndNothingStored() throws Exception {
        assign();

        var page = driverPage();

        assertThat(page.select("#driver-account input[name=discordUserId]").val()).isEqualTo(account);
        assertThat(page.select("#driver-account input[name=shown]").val()).isEmpty();
        assertThat(page.select("#driver-account").text()).contains("Suggested by name: falken" + id + ". Check it, then save");
        assertThat(stored().getDiscordUserId()).isNull();
    }

    @Test
    void givenMissingIntent_whenOpeningThePage_thenItWorksByHandAndNamesTheSwitch() throws Exception {
        when(discord.listGuildMembers(any(), any())).thenThrow(new DiscordAuthException("no", null, true));

        var page = driverPage();

        assertThat(page.select("#driver-account input[name=discordUserId]").val()).isEmpty();
        assertThat(page.select("#driver-account").text()).contains("Switch on \"Server Members Intent\"");
    }

    @Test
    void givenLinkedDriver_whenOpeningThePage_thenNamesTheAccountWithoutReadingTheMemberList() throws Exception {
        assign();
        accounts.change(driver.getId(), account, null);
        doReturn(new GuildMember("Nick", new MemberUser(account, "falken", null, false))).when(discord).fetchGuildMember(GUILD, account);

        var page = driverPage();

        assertThat(page.select("#driver-account").text()).contains("Linked with Nick", "Give team role");
        verify(discord, never()).listGuildMembers(any(), any());
    }

    @Test
    void givenAccount_whenSaving_thenLinksAndGivesTheRole() throws Exception {
        assign();

        var messages = send(post("/admin/drivers/{id}/discord-account", driver.getId()).param("discordUserId", account).param("shown", ""));

        assertThat(messages.get("successMessage")).isEqualTo("Discord account saved. " + driver.getPsnId() + " has the Discord role of " + main.getShortName());
        assertThat(stored().getDiscordUserId()).isEqualTo(account);
        verify(discord).addMemberRole(GUILD, account, ROLE);
    }

    @Test
    void givenLinkedDriver_whenClearingTheAccount_thenTheRoleGoes() throws Exception {
        assign();
        accounts.change(driver.getId(), account, null);

        var messages = send(post("/admin/drivers/{id}/discord-account", driver.getId()).param("discordUserId", "").param("shown", account));

        assertThat(stored().getDiscordUserId()).isNull();
        assertThat(messages.get("successMessage").toString()).startsWith("Discord account removed. The earlier Discord account of");
        verify(discord).removeMemberRole(GUILD, account, ROLE);
    }

    @Test
    void givenInvalidAccount_whenSaving_thenRefusedAndTheTextStays() throws Exception {
        var result = mvc.perform(post("/admin/drivers/{id}/discord-account", driver.getId()).param("discordUserId", "falk").param("shown", "")).andReturn();

        assertThat(result.getFlashMap().get("errorMessage")).isEqualTo("Discord user ID of " + driver.getPsnId() + " must have 17 to 20 digits");
        var page = Jsoup.parse(mvc.perform(get("/admin/drivers/{id}/edit", driver.getId()).flashAttrs(result.getFlashMap())).andReturn()
                .getResponse().getContentAsString());
        assertThat(page.select("#driver-account input[name=discordUserId]").val()).isEqualTo("falk");
    }

    @Test
    void givenDriverWithoutDiscord_whenMarked_thenThePageAsksNoMoreAndTakesItBack() throws Exception {
        send(post("/admin/drivers/{id}/not-on-discord", driver.getId()).param("marked", "true"));

        assertThat(stored().isNotOnDiscord()).isTrue();
        assertThat(driverPage().select("#driver-account").text()).contains("Not on Discord").doesNotContain("Suggested");

        send(post("/admin/drivers/{id}/not-on-discord", driver.getId()).param("marked", "false"));

        assertThat(stored().isNotOnDiscord()).isFalse();
    }

    @Test
    void givenLinkedDriver_whenRepeatingTheRole_thenItIsGivenAgain() throws Exception {
        assign();
        accounts.change(driver.getId(), account, null);

        var messages = send(post("/admin/drivers/{id}/discord-role", driver.getId()));

        assertThat(messages.get("successMessage")).isEqualTo(driver.getPsnId() + " has the Discord role of " + main.getShortName());
    }

    @Test
    void givenDiscordFailure_whenRemovingFromTheSeason_thenTheRemovalStaysASuccessWithAWarning() throws Exception {
        assign();
        accounts.change(driver.getId(), account, null);
        doThrow(new DiscordTransientException("slow", null)).when(discord).removeMemberRole(any(), any(), any());

        var messages = send(post("/admin/drivers/{id}/remove-from-season", driver.getId())
                .param("seasonId", season.getId().toString()).param("shown", "DEREGISTER"));

        assertThat(messages.get("successMessage").toString()).contains(" left ");
        assertThat(messages.get("warningMessage")).isEqualTo("The Discord role of " + driver.getPsnId() + " was not changed. Change it in Discord");
        assertThat(messages).doesNotContainKey("errorMessage");
    }

    @Test
    void givenLinkedDriver_whenAssigning_thenTheMessageNamesTheRole() throws Exception {
        accounts.change(driver.getId(), account, null);

        var messages = send(post("/admin/drivers/{id}/assign", driver.getId())
                .param("seasonId", season.getId().toString()).param("teamId", main.getId().toString()));

        assertThat(messages.get("successMessage").toString()).endsWith(driver.getPsnId() + " has the Discord role of " + main.getShortName());
    }

    @Test
    void givenRequestForANewDriver_whenOpened_thenTheSuggestionIsFilledInAndApprovingLinksHim() throws Exception {
        var fresh = "Zyx" + id;
        members(member(account, "zyx" + id, ROLE));
        var request = request(RosterRequestKind.ADD, null, fresh);

        var form = requestForm(request);

        assertThat(form.select("input[name=discordUserId]").val()).isEqualTo(account);
        assertThat(form.text()).contains("Suggested by name: zyx" + id + ". Check it");

        var messages = send(decision(request, "approve", form).param("discordUserId", account));

        assertThat(drivers.findByPsnId(fresh).orElseThrow().getDiscordUserId()).isEqualTo(account);
        assertThat(messages.get("successMessage").toString()).contains("joined the roster").endsWith(fresh + " has the Discord role of " + main.getShortName());
        verify(discord).addMemberRole(GUILD, account, ROLE);
    }

    @Test
    void givenLinkedDriver_whenOpened_thenThePageNamesTheAccountInsteadOfAField() throws Exception {
        accounts.change(driver.getId(), account, null);
        doReturn(new GuildMember("Nick", new MemberUser(account, "falken", null, false))).when(discord).fetchGuildMember(GUILD, account);
        var request = request(RosterRequestKind.ADD, driver, null);

        var item = requestItem(request);

        assertThat(item.select("input[name=discordUserId]")).isEmpty();
        assertThat(item.text()).contains("Discord account: Nick");
        verify(discord, never()).listGuildMembers(any(), any());
    }

    @Test
    void givenRemoval_whenOpened_thenItSaysWhatHappensToTheRole() throws Exception {
        assign();
        var request = request(RosterRequestKind.REMOVE, driver, null);
        assertThat(requestItem(request).text()).contains("No Discord account linked. Check the role in Discord");

        accounts.change(driver.getId(), account, null);
        assertThat(requestItem(request).text()).contains("Removes the Discord role of " + main.getShortName() + " from " + account);

        var messages = send(decision(request, "approve", requestForm(request)));

        assertThat(messages.get("successMessage").toString()).endsWith(driver.getPsnId() + " no longer has the Discord role of " + main.getShortName());
        verify(discord).removeMemberRole(GUILD, account, ROLE);
    }

    @Test
    void givenRefusedAccount_whenApproving_thenTheTypedTextStays() throws Exception {
        var request = request(RosterRequestKind.ADD, driver, null);

        var page = Jsoup.parse(mvc.perform(decision(request, "approve", requestForm(request)).param("discordUserId", "falk")).andReturn()
                .getResponse().getContentAsString());

        assertThat(page.select("#request-" + request + " input[name=discordUserId]").val()).isEqualTo("falk");
        assertThat(page.select("#request-" + request + " .field-error").text()).contains("must have 17 to 20 digits");
    }

    @Test
    void givenDiscordFailure_whenApproving_thenTheRequestIsApprovedWithAWarning() throws Exception {
        accounts.change(driver.getId(), account, null);
        doThrow(new DiscordTransientException("slow", null)).when(discord).addMemberRole(any(), any(), any());
        var request = request(RosterRequestKind.ADD, driver, null);

        var messages = send(decision(request, "approve", requestForm(request)));

        assertThat(messages.get("successMessage").toString()).contains("joined the roster");
        assertThat(messages.get("warningMessage")).isEqualTo("The Discord role of " + driver.getPsnId() + " was not changed. Change it in Discord");
        assertThat(requests.findById(request).orElseThrow().getStatus()).isEqualTo(RosterRequestStatus.APPROVED);
    }

    @Test
    void givenSelectedRequests_whenApprovingTogether_thenRolesFollowAndDriversWithoutAccountAreNamed() throws Exception {
        accounts.change(driver.getId(), account, null);
        var fresh = "Zyx" + id;
        var known = request(RosterRequestKind.ADD, driver, null);
        var created = request(RosterRequestKind.ADD, null, fresh);
        var page = page("/admin/roster-requests");

        var messages = send(post("/admin/roster-requests/approve-selected").param("generation", page.select("#approve-selected input[name=generation]").val())
                .param("selected", page.select("#request-" + known + " input[name=selected]").val(), page.select("#request-" + created + " input[name=selected]").val()));

        assertThat(messages.get("successMessage")).isEqualTo("Approved 2 requests. " + driver.getPsnId() + " has the Discord role of " + main.getShortName()
                + ". " + fresh + " has no Discord account here. No role was changed");
        assertThat(drivers.findByPsnId(fresh).orElseThrow().getDiscordUserId()).as("a suggestion is never stored unseen").isNull();
    }

    @Test
    void givenRejection_whenSent_thenNoRoleChanges() throws Exception {
        accounts.change(driver.getId(), account, null);
        var request = request(RosterRequestKind.ADD, driver, null);

        send(decision(request, "reject", requestForm(request)).param("reason", "Not yet"));

        verify(discord, never()).addMemberRole(any(), any(), any());
        verify(discord, never()).removeMemberRole(any(), any(), any());
    }

    @Test
    void givenLinkedDriverInALineup_whenApplied_thenHeJoinsTheRosterAndGetsTheRole() throws Exception {
        accounts.change(driver.getId(), account, null);
        var race = tx.execute(status -> {
            var matchday = helper.createMatchdayInRegularPhase(season, "Test_Accounts MD " + id, 1);
            return helper.createRace(matchday, helper.createMatch(matchday, main, rival));
        });
        lineups.correct(race.getId(), main.getId(), 0, UUID.randomUUID(), new ManagementPickActor("test-manager"),
                new LineupPayload(6, List.of(new LineupPayload.Entry(driver.getId(), driver.getPsnId(), null))), "Team e-mail");

        var messages = send(post("/admin/matchday-lineups/{race}/{team}/apply", race.getId(), main.getId()).param("expectedVersion", "1")
                .param("revisionNumber", "1").param("expectedGeneration", epoch.managementGeneration()));

        assertThat(messages.get("successMessage")).isEqualTo("Lineup applied to the race lineup. Publication remains separate. "
                + driver.getPsnId() + " has the Discord role of " + main.getShortName());
        verify(discord).addMemberRole(GUILD, account, ROLE);
    }

    @Test
    void givenDriversOfATeam_whenOpeningTheLinkPage_thenOffersItsMembersWithTheSuggestionSelected() throws Exception {
        // given
        assign();
        var odd = register("Odd" + id);
        var marked = register("Mark" + id);
        accounts.markNotOnDiscord(marked.getId(), true);
        members(member("1".repeat(18), "zebra", ROLE), member(account, "falken" + id, ROLE), member("2".repeat(18), "stranger"));

        // when
        var page = page("/admin/drivers/discord-accounts");

        // then
        assertThat(page.select("#teamId option[selected]").text()).isEqualTo(main.getShortName() + " (2)");
        assertThat(page.select(".account-row").eachAttr("data-driver")).containsExactlyInAnyOrder(driver.getId().toString(), odd.getId().toString());
        var suggested = page.selectFirst("[data-driver=" + driver.getId() + "]");
        assertThat(suggested.select("option[selected]").val()).isEqualTo(account);
        assertThat(suggested.text()).contains("Suggested by name");
        assertThat(suggested.select("optgroup[label=Similar names] option").eachAttr("value")).containsExactly(account);
        var other = page.selectFirst("[data-driver=" + odd.getId() + "]");
        assertThat(other.select("option[selected]")).isEmpty();
        assertThat(other.select("option").eachText()).containsExactly("Choose a member", "Not on Discord", "falken" + id, "zebra");
    }

    @Test
    void givenMemberWithTheNameButWithoutTheRole_whenOpeningThePages_thenOnlyTheDriverPageSuggestsHimAndSaysSo() throws Exception {
        assign();
        members(member(account, "falken" + id));

        var row = page("/admin/drivers/discord-accounts").selectFirst("[data-driver=" + driver.getId() + "]");
        assertThat(row.select("option").eachText()).containsExactly("Choose a member", "Not on Discord");
        assertThat(row.select("option[selected]")).isEmpty();

        var page = driverPage();
        assertThat(page.select("#driver-account input[name=discordUserId]").val()).isEqualTo(account);
        assertThat(page.select("#driver-account").text()).contains("Suggested by name: falken" + id + ", who does not have the role of the team. Check it");
    }

    @Test
    void givenChosenMembers_whenSaving_thenLinksMarksAndLeavesTheRest() throws Exception {
        // given
        assign();
        var odd = register("Odd" + id);
        var open = register("Open" + id);

        // when
        var messages = send(post("/admin/drivers/discord-accounts").param("teamId", main.getId().toString())
                .param("accounts[" + driver.getId() + "]", account).param("accounts[" + odd.getId() + "]", "none").param("accounts[" + open.getId() + "]", ""));

        // then
        assertThat(messages.get("successMessage")).isEqualTo("Linked 1 driver. Marked 1 as not on Discord");
        assertThat(stored().getDiscordUserId()).isEqualTo(account);
        assertThat(drivers.findById(odd.getId()).orElseThrow().isNotOnDiscord()).isTrue();
        assertThat(drivers.findById(open.getId()).orElseThrow().getDiscordUserId()).isNull();
        verify(discord, never().description("he has the role already")).addMemberRole(any(), any(), any());
    }

    @Test
    void givenMemberWithoutTheRole_whenSaving_thenHeGetsIt() throws Exception {
        assign();
        members(member(account, "falken" + id));

        var messages = send(post("/admin/drivers/discord-accounts").param("teamId", main.getId().toString()).param("accounts[" + driver.getId() + "]", account));

        verify(discord).addMemberRole(GUILD, account, ROLE);
        assertThat(messages.get("successMessage")).isEqualTo("Linked 1 driver. " + driver.getPsnId() + " has the Discord role of " + main.getShortName());
    }

    @Test
    void givenOneMemberForTwoDrivers_whenSaving_thenTheSecondRowStaysWithItsReason() throws Exception {
        // given
        assign();
        var second = register("Second" + id);
        accounts.change(driver.getId(), account, null);
        var third = register("Third" + id);

        // when
        var result = mvc.perform(post("/admin/drivers/discord-accounts").param("teamId", main.getId().toString())
                .param("accounts[" + second.getId() + "]", account).param("accounts[" + third.getId() + "]", "4".repeat(18))).andReturn();

        // then
        assertThat(drivers.findById(third.getId()).orElseThrow().getDiscordUserId()).as("one refusal stops nobody else").isEqualTo("4".repeat(18));
        var page = Jsoup.parse(mvc.perform(get("/admin/drivers/discord-accounts").param("teamId", main.getId().toString()).flashAttrs(result.getFlashMap()))
                .andReturn().getResponse().getContentAsString());
        assertThat(page.select("[data-driver=" + second.getId() + "] .field-error").text()).isEqualTo("This Discord account belongs to " + driver.getPsnId());
    }

    @Test
    void givenDriverOfAnotherTeam_whenSaving_thenRefused() throws Exception {
        driverService.assignToSeason(driver.getId(), season.getId(), rival.getId(), false);

        var messages = send(post("/admin/drivers/discord-accounts").param("teamId", main.getId().toString()).param("accounts[" + driver.getId() + "]", account));

        assertThat(messages.get("warningMessage")).isEqualTo(driver.getPsnId() + " is not open for this team. Reload the page");
        assertThat(stored().getDiscordUserId()).isNull();
    }

    @Test
    void givenDiscordStopsAnswering_whenSavingATeam_thenAllLinksStayAfterOneCall() throws Exception {
        // given
        assign();
        var second = register("Second" + id);
        members();
        doThrow(new DiscordTransientException("slow", null)).when(discord).addMemberRole(any(), any(), any());

        // when
        var messages = send(post("/admin/drivers/discord-accounts").param("teamId", main.getId().toString())
                .param("accounts[" + driver.getId() + "]", account).param("accounts[" + second.getId() + "]", "5".repeat(18)));

        // then
        verify(discord).addMemberRole(any(), any(), any());
        assertThat(messages.get("successMessage")).isEqualTo("Linked 2 drivers");
        assertThat(messages.get("warningMessage").toString()).contains(driver.getPsnId(), second.getPsnId());
    }

    @Test
    void givenNoMemberListOrNoSeason_whenOpeningTheLinkPage_thenItSaysWhy() throws Exception {
        assign();
        doThrow(new DiscordAuthException("no", null, true)).when(discord).listGuildMembers(any(), any());

        var page = page("/admin/drivers/discord-accounts");
        assertThat(page.text()).contains("Switch on \"Server Members Intent\"");
        assertThat(page.select(".account-row a").eachText()).containsExactly(driver.getPsnId());
        assertThat(page.select(".account-row select")).isEmpty();

        jdbc.update("update seasons set active = false");
        assertThat(page("/admin/drivers/discord-accounts").text()).contains("There is no active season");
    }

    @Test
    void givenMarkedDriver_whenHisRequestIsOpened_thenNothingIsFilledIn() throws Exception {
        accounts.markNotOnDiscord(driver.getId(), true);

        var form = requestForm(request(RosterRequestKind.ADD, driver, null));

        assertThat(form.select("input[name=discordUserId]").val()).isEmpty();
        assertThat(form.text()).contains("Marked as not on Discord");
    }

    @Test
    void givenDriverWhoNoLongerExists_whenSavingATeam_thenTheOthersAreLinkedAndThePageSaysSo() throws Exception {
        assign();

        var messages = send(post("/admin/drivers/discord-accounts").param("teamId", main.getId().toString())
                .param("accounts[" + UUID.randomUUID() + "]", "7".repeat(18)).param("accounts[" + driver.getId() + "]", account));

        assertThat(messages.get("warningMessage")).isEqualTo("A driver of the page no longer exists. Reload the page");
        assertThat(stored().getDiscordUserId()).isEqualTo(account);
    }

    @Test
    void givenRefusalAndNoMemberList_whenTheTeamPageReturns_thenTheRefusalShows() throws Exception {
        assign();
        doThrow(new DiscordTransientException("slow", null)).when(discord).listGuildMembers(any(), any());

        var page = Jsoup.parse(mvc.perform(get("/admin/drivers/discord-accounts").param("teamId", main.getId().toString())
                .flashAttr("refusals", Map.of(driver.getId().toString(), "Refused"))).andReturn().getResponse().getContentAsString());

        assertThat(page.select("[data-driver=" + driver.getId() + "] .field-error").text()).isEqualTo("Refused");
    }

    @Test
    void givenLinkedSourceOfAnotherTeam_whenMerging_thenTheAccountSwapsTheRoles() throws Exception {
        assign();
        accounts.change(driver.getId(), account, null);
        var target = helper.createDriver("Target" + id, "Test Target");
        driverService.assignToSeason(target.getId(), season.getId(), rival.getId(), false);
        jdbc.update("update teams set discord_role_id = '400000000000000062' where id = ?", rival.getId());

        var messages = send(post("/admin/drivers/{id}/merge", driver.getId()).param("targetId", target.getId().toString()));

        verify(discord).removeMemberRole(GUILD, account, ROLE);
        verify(discord).addMemberRole(GUILD, account, "400000000000000062");
        assertThat(messages.get("successMessage").toString()).contains(target.getPsnId() + " no longer has the Discord role of " + main.getShortName());
    }

    @Test
    void givenLinkedTarget_whenMergingARegisteredSource_thenHeGetsTheRoleOfTheRosterHeTakesOver() throws Exception {
        assign();
        var target = helper.createDriver("Target" + id, "Test Target");
        accounts.change(target.getId(), account, null);

        send(post("/admin/drivers/{id}/merge", driver.getId()).param("targetId", target.getId().toString()));

        verify(discord).addMemberRole(GUILD, account, ROLE);
    }

    private Driver register(String psnId) {
        var created = helper.createDriver(psnId, psnId);
        driverService.assignToSeason(created.getId(), season.getId(), main.getId(), false);
        return created;
    }

    private UUID request(RosterRequestKind kind, Driver who, String psnId) {
        var request = new RosterRequest();
        request.setSeason(season);
        request.setTeam(main);
        request.setKind(kind);
        request.setDriver(who);
        request.setPsnId(psnId);
        request.setBatchId(UUID.randomUUID());
        request.setChannelId("200000000000000061");
        request.setSubmittedBy("300000000000000061");
        request.setSubmittedAt(Instant.parse("2027-02-01T18:00:00Z"));
        return requests.saveAndFlush(request).getId();
    }

    private Element requestItem(UUID request) throws Exception {
        return page("/admin/roster-requests").selectFirst("#request-" + request);
    }

    private Element requestForm(UUID request) throws Exception {
        return requestItem(request).selectFirst("form");
    }

    private static MockHttpServletRequestBuilder decision(UUID request, String decision, Element form) {
        return post("/admin/roster-requests/{id}/{decision}", request, decision)
                .param("generation", form.select("input[name=generation]").val()).param("token", form.select("input[name=token]").val());
    }

    private void assign() {
        driverService.assignToSeason(driver.getId(), season.getId(), main.getId(), false);
    }

    private Driver stored() {
        return drivers.findById(driver.getId()).orElseThrow();
    }

    private Document driverPage() throws Exception {
        return page("/admin/drivers/" + driver.getId() + "/edit");
    }

    private Document page(String address) throws Exception {
        return Jsoup.parse(mvc.perform(get(address)).andReturn().getResponse().getContentAsString());
    }

    private Map<String, Object> send(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getFlashMap();
    }

    private void members(ListedMember... listed) throws Exception {
        when(discord.listGuildMembers(any(), any())).thenReturn(List.of(listed));
    }

    private static ListedMember member(String userId, String username, String... roles) {
        return new ListedMember(null, new MemberUser(userId, username, null, false), List.of(roles));
    }
}
