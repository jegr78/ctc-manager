package org.ctc.admin.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.ctc.domain.model.CommunityLink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CommunityLinkRowTest {

    private final List<CommunityLink> links = IntStream.range(0, 3).mapToObj(index -> {
        var link = new CommunityLink();
        link.setId(new UUID(0, index));
        return link;
    }).toList();

    @Test
    void givenNoMove_whenListing_thenPositionsCountFromOneAndNothingTakesTheFocus() {
        // when
        var rows = CommunityLinkRow.of(links, null, false);

        // then
        assertThat(rows).extracting(CommunityLinkRow::position).containsExactly(1, 2, 3);
        assertThat(rows).extracting(CommunityLinkRow::first).containsExactly(true, false, false);
        assertThat(rows).extracting(CommunityLinkRow::last).containsExactly(false, false, true);
        assertThat(rows).noneMatch(row -> row.focusUp() || row.focusDown());
    }

    @Test
    void givenStoredTextThatIsNoWebAddress_whenListing_thenItIsNotPublished() {
        // given
        links.get(0).setUrl("https://example.test/");
        links.get(1).setUrl("javascript:alert(1)");

        // when / then
        assertThat(CommunityLinkRow.of(links, null, false)).extracting(CommunityLinkRow::published).containsExactly(true, false, false);
    }

    @ParameterizedTest
    @CsvSource({"0,true,false", "1,true,true", "1,false,false", "2,false,true"})
    void givenMovedLink_whenListing_thenTheFocusIsOnAnEnabledButtonOfThatLink(int position, boolean movedUp, boolean focusUp) {
        // when
        var rows = CommunityLinkRow.of(links, new UUID(0, position), movedUp);

        // then
        assertThat(rows.get(position)).matches(row -> row.focusUp() == focusUp && row.focusDown() != focusUp);
        assertThat(rows).filteredOn(row -> row.focusUp() || row.focusDown()).hasSize(1);
    }
}
