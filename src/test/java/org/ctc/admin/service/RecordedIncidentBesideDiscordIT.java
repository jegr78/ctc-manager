package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.incidents.PairingKey;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.ctc.domain.service.IncidentIntegrationFixture;
import org.ctc.domain.service.RecordedIncidentPublicReadService;
import org.ctc.domain.service.RecordedIncidentService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("integration")
class RecordedIncidentBesideDiscordIT extends IncidentIntegrationFixture {

    @Autowired RecordedIncidentAdminService pages;
    @Autowired RecordedIncidentService recorded;
    @Autowired RecordedIncidentPublicReadService publicIncidents;

    @Test
    void givenDiscordReportAndRecordedIncident_whenReadingTheMatch_thenBothAreListedAndShareTheMatch() {
        // given
        windows.open(contextId, NOW.plusSeconds(3600), 0, manager);
        UUID report = reports.submit(windowId, fixture.race().getId(), 1, UUID.randomUUID(), actor, payload).reportId();
        recorded.create(fixture.race().getId(), null, RecordedIncidentValues.of(null, null, "Test report", null, null, null, null, null));

        // when
        var section = tx.execute(status -> pages.forMatch(fixture.match().getId()));
        var match = tx.execute(status -> publicIncidents.matchesOfReports(List.of(report)));

        // then
        assertThat(section.discord()).extracting(RecordedIncidentAdminService.DiscordCase::id).containsExactly(report);
        assertThat(section.recorded()).hasSize(1);
        assertThat(section.count()).isEqualTo(2);
        assertThat(match).containsOnlyKeys(report).extractingByKey(report).extracting(PairingKey::id).isEqualTo(fixture.match().getId());
    }
}
