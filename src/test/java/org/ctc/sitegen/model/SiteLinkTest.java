package org.ctc.sitegen.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.ctc.domain.model.CommunityLink;
import org.junit.jupiter.api.Test;

class SiteLinkTest {

    @Test
    void givenStoredTextThatIsNoWebAddress_whenPublishing_thenItIsLeftOutAndTheOrderStays() {
        // when
        var links = SiteLink.of(List.of(link("Test A", "https://discord.gg/a"), link("Test B", "javascript:alert(1)"), link("Test C", "https://example.test/c")));

        // then
        assertThat(links).containsExactly(new SiteLink("Test A", "https://discord.gg/a"), new SiteLink("Test C", "https://example.test/c"));
        assertThat(links).extracting(SiteLink::getIcon).containsExactly("discord", "external");
    }

    private static CommunityLink link(String name, String url) {
        var link = new CommunityLink();
        link.setName(name);
        link.setUrl(url);
        return link;
    }
}
