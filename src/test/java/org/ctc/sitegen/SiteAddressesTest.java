package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.ctc.domain.model.PhaseType;
import org.junit.jupiter.api.Test;

class SiteAddressesTest {

    private final UUID id = UUID.fromString("0a1b2c3d-0000-4000-8000-000000000001");

    @Test
    void whenNamingPagesOfAPhaseGroupOrMatchday_thenOnlyIdsAndFixedWordsAppear() {
        // when / then
        assertThat(SiteAddresses.page(SiteAddresses.ofPhase(SiteAddresses.STANDINGS, PhaseType.REGULAR))).isEqualTo("standings-regular.html");
        assertThat(SiteAddresses.page(SiteAddresses.ofGroup(SiteAddresses.MATCHDAYS, PhaseType.REGULAR, id)))
                .isEqualTo("matchdays-regular-group-" + id + ".html");
        assertThat(SiteAddresses.after(SiteAddresses.ofPhase(SiteAddresses.STANDINGS, PhaseType.REGULAR), id))
                .isEqualTo("standings-regular-after-" + id + ".html");
        assertThat(SiteAddresses.inSeason(id, SiteAddresses.matchday(id))).isEqualTo("season/" + id + "/matchday/" + id + ".html");
        assertThat(SiteAddresses.season(id).playoff()).isEqualTo("season/" + id + "/playoff.html");
    }
}
