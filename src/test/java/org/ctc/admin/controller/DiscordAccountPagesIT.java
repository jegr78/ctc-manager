package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordRestClient.AccessMember;
import org.ctc.discord.DiscordRestClient.GuildMember;
import org.ctc.discord.DiscordRestClient.ListedMember;
import org.ctc.discord.DiscordRestClient.MemberUser;
import org.ctc.discord.exception.DiscordAuthException;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.DriverAccountService;
import org.ctc.domain.service.DriverService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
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
        when(discord.fetchAccessMember(any(), any())).thenReturn(new AccessMember(null, List.of(ROLE)));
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
        when(discord.fetchGuildMember(GUILD, account)).thenReturn(new GuildMember("Nick", new MemberUser(account, "falken", null, false)));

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
