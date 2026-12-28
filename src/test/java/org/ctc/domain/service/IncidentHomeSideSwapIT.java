package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.admin.service.DataAuditService;
import org.ctc.admin.service.HomeSideSwapService;
import org.ctc.domain.model.IncidentReportState;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("integration")
class IncidentHomeSideSwapIT extends IncidentIntegrationFixture {

    @Autowired private HomeSideSwapService swaps;
    @Autowired private DataAuditService audit;

    @Test
    void givenAnIncidentReport_whenHomeAndAwayAreSwapped_thenReportingGoesOnWithTheOriginalRecords() {
        // given
        windows.open(contextId, NOW.plusSeconds(3600), 0, manager);
        var report = reports.submit(windowId, fixture.race().getId(), 1, UUID.randomUUID(), actor, payload);

        // when
        swaps.swapMatch(fixture.match().getId(), fixture.homeTeam().getId());

        // then
        reports.withdraw(report.reportId(), 1, 1, UUID.randomUUID(), actor);
        reports.submit(windowId, fixture.race().getId(), 1, UUID.randomUUID(), actor, payload);
        clock.set(NOW.plusSeconds(3600));
        assertThat(windows.closeDue(windowId, NOW)).isTrue();
        tx.executeWithoutResult(status -> {
            var saved = reportRows.findById(report.reportId()).orElseThrow();
            assertThat(saved.getState()).isEqualTo(IncidentReportState.WITHDRAWN);
            assertThat(saved.getOriginalHomeTeam().getId()).isEqualTo(fixture.homeTeam().getId());
            assertThat(races.findById(fixture.race().getId()).orElseThrow().getHomeTeam().getId()).isEqualTo(fixture.awayTeam().getId());
        });
        assertThat(audit.audit().sections()).filteredOn(section -> section.category() == DataAuditFinding.Category.INCIDENT_REPORTS)
                .allSatisfy(section -> assertThat(section.findings()).isEmpty());
    }
}
