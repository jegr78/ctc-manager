package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.ctc.domain.model.CommunityLink;
import org.ctc.domain.repository.CommunityLinkRepository;
import org.ctc.domain.service.CommunityLinkService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@AutoConfigureMockMvc
@Tag("integration")
@Transactional
class CommunityLinkControllerIT {

    private static final String LIST = "/admin/community-links";

    @Autowired MockMvc mvc;
    @Autowired CommunityLinkService service;
    @Autowired CommunityLinkRepository repository;

    private CommunityLink first;
    private CommunityLink second;

    @BeforeEach
    void storeLinks() {
        repository.deleteAllInBatch();
        first = service.save(null, "Test <A>", "https://example.test/a");
        second = service.save(null, "Test B", "https://example.test/b");
    }

    @Test
    void givenLinks_whenOpeningThePage_thenItListsThemInOrderWithTheirActions() throws Exception {
        // when
        var page = page(LIST);

        // then
        assertThat(page.select("[data-testid=community-link] strong").eachText()).containsExactly("Test <A>", "Test B");
        assertThat(page.select("[data-testid=community-link] a[target=_blank]").eachText()).containsExactly("https://example.test/a", "https://example.test/b");
        assertThat(page.select("button[disabled]").eachAttr("aria-label")).containsExactly("Move Test <A> up", "Move Test B down");
        assertThat(page.select("form[action$=/delete]").eachAttr("data-confirm")).containsExactly("Delete the link \"Test <A>\"?", "Delete the link \"Test B\"?");
        assertThat(page.select("[autofocus]")).isEmpty();
        assertThat(page.select(".admin-list-intro a[href$=/admin/generate]")).as("the hint leads to the generation").hasSize(1);
        assertThat(page.select(".sidebar a[aria-current=page]").text()).isEqualTo("Community links");
    }

    @Test
    void givenNoLinks_whenOpeningThePage_thenItSaysSo() throws Exception {
        // given
        repository.deleteAllInBatch();

        // when / then
        assertThat(page(LIST).select(".empty-state").text()).startsWith("No community links yet.");
    }

    @Test
    void givenNewLink_whenSaving_thenItIsStoredLast() throws Exception {
        // when
        mvc.perform(post(LIST + "/save").param("name", " Test C ").param("url", "https://example.test/c"))
                .andExpect(redirectedUrl(LIST)).andExpect(flash().attribute("successMessage", "Saved \"Test C\"."));

        // then
        assertThat(names()).containsExactly("Test <A>", "Test B", "Test C");
    }

    @Test
    void givenRefusedValues_whenSaving_thenTheMessagesStandAtTheirFieldsAndTheInputStays() throws Exception {
        // when
        var form = submit("/save", "name", " ", "url", "ftp://example.test/a");

        // then
        assertThat(form.select("#link-name-error").text()).isEqualTo("Enter a name.");
        assertThat(form.select("#link-url-error").text()).startsWith("This is not a valid web address.");
        assertThat(form.select("#link-url").attr("value")).isEqualTo("ftp://example.test/a");
        assertThat(form.select("#link-url").attr("aria-invalid")).isEqualTo("true");
        assertThat(form.select("h1").text()).isEqualTo("New community link");
        assertThat(names()).hasSize(2);
    }

    @Test
    void givenAddressOfAnotherLink_whenSavingAnEdit_thenTheMessageNamesThatLink() throws Exception {
        // given
        assertThat(page(LIST + "/" + second.getId() + "/edit").select("#link-url").attr("value")).isEqualTo("https://example.test/b");

        // when
        var form = submit("/save", "id", second.getId().toString(), "name", "Test B", "url", "https://EXAMPLE.test/a");

        // then
        assertThat(form.select("#link-url-error").text()).isEqualTo("\"Test <A>\" already has this address.");
        assertThat(form.select("h1").text()).isEqualTo("Edit community link");
        assertThat(form.select("input[name=id]").attr("value")).isEqualTo(second.getId().toString());
    }

    @Test
    void givenTwoLinks_whenMovingOneUp_thenTheOrderChangesAndTheFocusStaysOnTheLink() throws Exception {
        // when
        var moved = mvc.perform(post(LIST + "/" + second.getId() + "/move").param("direction", "UP").param("position", "2"))
                .andExpect(redirectedUrl(LIST)).andExpect(flash().attribute("successMessage", "\"Test B\" is now number 1 of 2.")).andReturn();

        // then
        assertThat(names()).containsExactly("Test B", "Test <A>");
        var page = Jsoup.parse(mvc.perform(get(LIST).flashAttrs(moved.getFlashMap())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(page.select("[autofocus]").eachAttr("aria-label")).containsExactly("Move Test B down");
    }

    @Test
    void givenLink_whenDeletingTwice_thenItIsGoneAndTheSecondRequestFindsNothing() throws Exception {
        // when / then
        mvc.perform(post(LIST + "/" + first.getId() + "/delete")).andExpect(redirectedUrl(LIST))
                .andExpect(flash().attribute("successMessage", "Community link deleted."));
        assertThat(names()).containsExactly("Test B");
        mvc.perform(post(LIST + "/" + first.getId() + "/delete")).andExpect(status().isNotFound());
    }

    @Test
    void givenMovedLink_whenAStalePageMovesItAgain_thenNothingChangesAndAMessageSaysWhy() throws Exception {
        // given
        String move = LIST + "/" + second.getId() + "/move";
        mvc.perform(post(move).param("direction", "UP").param("position", "2"));

        // when
        mvc.perform(post(move).param("direction", "UP").param("position", "2")).andExpect(redirectedUrl(LIST))
                .andExpect(flash().attributeCount(1)).andExpect(flash().attribute("warningMessage", "The order has changed in the meantime. Check the list and move the link again."));

        // then
        assertThat(names()).containsExactly("Test B", "Test <A>");
    }

    @ParameterizedTest
    @ValueSource(strings = {"direction=left&position=2", "direction=&position=2", "position=2", "direction=UP", "direction=UP&position=x"})
    void givenUnknownDirectionOrPosition_whenMoving_thenRefusedAndNothingChanges(String query) throws Exception {
        // when / then
        mvc.perform(post(LIST + "/" + second.getId() + "/move?" + query)).andExpect(status().isBadRequest());
        assertThat(names()).containsExactly("Test <A>", "Test B");
    }

    @Test
    void givenStoredTextThatIsNoWebAddress_whenOpeningThePage_thenItIsPlainTextAndMarked() throws Exception {
        // given
        second.setUrl("javascript:alert(1)");
        repository.saveAndFlush(second);

        // when
        var row = page(LIST).select("[data-testid=community-link]").last();

        // then
        assertThat(row.select("a[target=_blank]")).isEmpty();
        assertThat(row.select(".ranking-team-name").text()).contains("javascript:alert(1)", "not published");
    }

    @Test
    void givenMalformedId_whenSaving_thenAnErrorIsShownAndNothingIsStored() throws Exception {
        // when
        var form = submit("/save", "id", "no-id", "name", "Test C", "url", "https://example.test/c");

        // then
        assertThat(form.select(".alert-error").text()).isEqualTo("This link cannot be identified. Go back to the list and open it again.");
        assertThat(form.select("h1").text()).isEqualTo("Edit community link");
        assertThat(form.select("#link-name").attr("value")).isEqualTo("Test C");
        assertThat(names()).hasSize(2);
    }

    private List<String> names() {
        return service.list().stream().map(CommunityLink::getName).toList();
    }

    private Document page(String path) throws Exception {
        return Jsoup.parse(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private Document submit(String path, String... fields) throws Exception {
        var request = post(LIST + path);
        for (int i = 0; i < fields.length; i += 2) request.param(fields[i], fields[i + 1]);
        return Jsoup.parse(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
}
