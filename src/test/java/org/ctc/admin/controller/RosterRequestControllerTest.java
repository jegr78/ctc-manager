package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.ctc.admin.dto.RosterRequestFilter;
import org.ctc.admin.service.RosterRequestAdminService;
import org.ctc.discord.service.RoleReport;
import org.ctc.discord.service.TeamRoleService;
import org.ctc.domain.service.SeasonManagementService;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

class RosterRequestControllerTest {

	@Test
	void givenATechnicalErrorAfterSomeApprovals_whenApprovingTogether_thenTheirRolesStillFollow() {
		// given
		var service = mock(RosterRequestAdminService.class);
		var roles = mock(TeamRoleService.class);
		when(service.approveSelected(any(), any(), any())).thenThrow(new IllegalStateException("database"));
		when(roles.applyMoves()).thenReturn(new RoleReport(List.of(), List.of()));
		var controller = new RosterRequestController(service, mock(SeasonManagementService.class), roles);

		// when / then
		assertThatThrownBy(() -> controller.approveSelected(mock(RosterRequestFilter.class), "", List.of("x"), null, new RedirectAttributesModelMap()))
				.isInstanceOf(IllegalStateException.class);
		verify(roles).applyMoves();
	}
}
