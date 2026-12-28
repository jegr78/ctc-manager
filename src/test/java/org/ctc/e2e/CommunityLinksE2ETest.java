package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.service.CommunityLinkService;
import org.ctc.sitegen.SiteGeneratorService;
import org.ctc.sitegen.SiteProperties;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@Tag("e2e")
class CommunityLinksE2ETest extends PlaywrightConfig {

    private static final Path SITE = SitegenTestDir.create("community-links-e2e").resolve("site");

    private record Stored(UUID id, String name, String url, int position, Timestamp created, Timestamp updated) {
    }

    @Autowired CommunityLinkService links;
    @Autowired SiteGeneratorService generator;
    @Autowired SiteProperties properties;
    @Autowired JdbcTemplate jdbc;

    private List<Stored> original;
    private String outputDir;

    @BeforeEach
    void seed() {
        outputDir = properties.getOutputDir();
        original = jdbc.query("select * from community_links", (row, index) -> new Stored(row.getObject("id", UUID.class), row.getString("name"),
                row.getString("url"), row.getInt("sort_index"), row.getTimestamp("created_at"), row.getTimestamp("updated_at")));
        jdbc.update("delete from community_links");
        links.save(null, "Test A", "https://example.test/a");
        links.save(null, "Test B", "https://discord.gg/test-b");
        links.save(null, "Test C", "https://example.test/" + "c".repeat(120));
        setupPage();
    }

    @AfterEach
    void cleanUp() {
        teardownPage();
        properties.setOutputDir(outputDir);
        jdbc.update("delete from community_links");
        for (var link : original) jdbc.update("insert into community_links (id, name, url, sort_index, created_at, updated_at) values (?, ?, ?, ?, ?, ?)",
                link.id(), link.name(), link.url(), link.position(), link.created(), link.updated());
    }

    @ParameterizedTest
    @CsvSource({"1440,1000", "390,844"})
    void givenLinks_whenAddingEditingOrderingAndDeleting_thenTheWebsiteShowsTheResult(int width, int height) {
        // given
        page.setViewportSize(width, height);
        page.navigate(url("/admin/community-links"));
        assertFits();

        // when
        page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("New link")).click();
        page.getByLabel("Name").fill("Test D");
        page.getByLabel("Web address").fill("https://discord.gg/TEST-B");
        save();
        assertThat(page.locator("#link-url-error")).hasText("\"Test B\" already has this address.");
        assertThat(page.getByLabel("Name")).hasValue("Test D");
        assertFits();
        page.getByLabel("Web address").fill("https://youtube.com/@test-d");
        save();
        assertThat(names()).hasText(new String[]{"Test A", "Test B", "Test C", "Test D"});

        page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Edit Test A")).click();
        page.getByLabel("Name").fill("Test A2");
        save();

        button("Move Test D up").click();
        assertThat(names()).hasText(new String[]{"Test A2", "Test B", "Test D", "Test C"});
        assertThat(button("Move Test D up")).isFocused();

        page.onceDialog(Dialog::dismiss);
        button("Delete Test B").click();
        assertThat(names()).hasCount(4);
        page.onceDialog(Dialog::accept);
        button("Delete Test B").click();
        assertThat(page.locator(".alert-success")).hasText("Community link deleted.");
        assertThat(names()).hasText(new String[]{"Test A2", "Test D", "Test C"});
        assertThat(page.locator(".community-links .ranking-item .btn").all()).allSatisfy(control -> assertThat(control.boundingBox().height).as("touch height").isGreaterThanOrEqualTo(44));

        // then
        properties.setOutputDir(SITE.toString());
        assertThat(generator.generate().getErrors()).isEmpty();
        page.navigate(SITE.resolve("links.html").toUri().toString());
        assertThat(page.locator(".link-card-name")).hasText(new String[]{"Test A2", "Test D", "Test C"});
        assertFits();
    }

    @ParameterizedTest
    @ValueSource(ints = {320, 360})
    void givenSmallPhone_whenOpeningListAndForm_thenNothingOverflowsAndEveryButtonIsInItsRow(int width) {
        // given
        page.setViewportSize(width, 640);

        // when
        page.navigate(url("/admin/community-links"));

        // then
        assertFits();
        assertThat((Boolean) page.evaluate("""
                Array.from(document.querySelectorAll('.ranking-item')).every(row => Array.from(row.querySelectorAll('a, button'))
                    .every(control => control.getBoundingClientRect().right <= row.getBoundingClientRect().right))""")).as("controls stay inside their row").isTrue();
        page.navigate(url("/admin/community-links/new"));
        assertFits();
    }

    @Test
    void givenKeyboardOnly_whenMovingALink_thenRepeatedPressesMoveItToTheEnd() {
        // given
        page.navigate(url("/admin/community-links"));
        button("Move Test A down").focus();

        // when
        page.keyboard().press("Enter");
        assertThat(page.locator(".alert-success")).hasText("\"Test A\" is now number 2 of 3.");
        assertThat(button("Move Test A down")).isFocused();
        page.keyboard().press("Enter");

        // then
        assertThat(page.locator(".alert-success")).hasText("\"Test A\" is now number 3 of 3.");
        assertThat(names()).hasText(new String[]{"Test B", "Test C", "Test A"});
        assertThat(button("Move Test A up")).isFocused();
    }

    @Test
    void whenDoubleClickingAnArrow_thenTheLinkMovesOnceWithoutAnError() {
        // given
        page.navigate(url("/admin/community-links"));

        // when
        button("Move Test A down").dblclick();

        // then
        assertThat(page.locator(".alert-success")).hasText("\"Test A\" is now number 2 of 3.");
        assertThat(page.locator(".alert-error")).hasCount(0);
        assertThat(names()).hasText(new String[]{"Test B", "Test A", "Test C"});
    }

    private Locator names() {
        return page.locator("[data-testid=community-link] strong");
    }

    private Locator button(String name) {
        return page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true));
    }

    private void save() {
        button("Save").click();
    }

    private void assertFits() {
        assertThat((Boolean) page.evaluate("document.documentElement.scrollWidth <= document.documentElement.clientWidth")).as("no sideways scrolling").isTrue();
    }
}
