package org.ctc.admin.controller;

import jakarta.servlet.http.HttpServletRequest;
import java.util.function.LongSupplier;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.service.RosterRequestAdminService;
import org.ctc.domain.service.TeamSignupDecisionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.thymeleaf.context.LazyContextVariable;

@ControllerAdvice
@RequiredArgsConstructor
public class GlobalModelAdvice {

	private final TeamSignupDecisionService signups;
	private final RosterRequestAdminService rosterRequests;

	@Value("${app.version}")
	private String appVersion;

	@ModelAttribute("appVersion")
	public String appVersion() {
		return appVersion;
	}

	/** The number of open signups for the sidebar, counted only when a page shows it; null outside the admin pages. */
	@ModelAttribute("openSignups")
	public LazyContextVariable<Long> openSignups(HttpServletRequest request) {
		return sidebarCount(request, signups::openCount);
	}

	/** Like {@link #openSignups}, for the roster requests of all seasons. */
	@ModelAttribute("openRosterRequests")
	public LazyContextVariable<Long> openRosterRequests(HttpServletRequest request) {
		return sidebarCount(request, rosterRequests::openCount);
	}

	private static LazyContextVariable<Long> sidebarCount(HttpServletRequest request, LongSupplier count) {
		String uri = request.getRequestURI();
		if (uri == null || !uri.startsWith("/admin") || uri.startsWith("/admin/access-denied")) {
			return null;
		}
		return new LazyContextVariable<>() {
			@Override
			protected Long loadValue() {
				return count.getAsLong();
			}
		};
	}

	@ModelAttribute("activeRoute")
	public String activeRoute(HttpServletRequest request) {
		String uri = request.getRequestURI();
		if (uri == null || !uri.startsWith("/admin")) {
			return null;
		}
		if (uri.startsWith("/admin/tools/power-rankings")) return "power-rankings";
		if (uri.startsWith("/admin/tools/team-cards")) return "team-cards";
		if (uri.startsWith("/admin/tools/template-editors")) return "template-editors";
		if (uri.startsWith("/admin/discord-config")) return "discord-config";
		if (uri.startsWith("/admin/racecast")) return "racecast";
		if (uri.startsWith("/admin/discord")) return "discord-posts";
		if (uri.startsWith("/admin/race-scorings")) return "race-scorings";
		if (uri.startsWith("/admin/match-scorings")) return "match-scorings";
		if (uri.startsWith("/admin/seasons")) return "seasons";
		if (uri.startsWith("/admin/swiss-rounds")) return "matchdays";
		if (uri.startsWith("/admin/matchday-picks")) return "matchdays";
		if (uri.startsWith("/admin/matchday-lineups")) return "matchdays";
		if (uri.startsWith("/admin/matchdays")) return "matchdays";
		if (uri.startsWith("/admin/matches")) return "matchdays";
		if (uri.startsWith("/admin/races")) return "races";
		if (uri.startsWith("/admin/recorded-incidents")) return "races";
		if (uri.startsWith("/admin/playoffs")) return "playoffs";
		if (uri.startsWith("/admin/playoff-matchups")) return "playoffs";
		if (uri.startsWith("/admin/signups")) return "signups";
		if (uri.startsWith("/admin/roster-requests")) return "roster-requests";
		if (uri.startsWith("/admin/teams")) return "teams";
		if (uri.startsWith("/admin/drivers")) return "drivers";
		if (uri.startsWith("/admin/cars")) return "cars";
		if (uri.startsWith("/admin/tracks")) return "tracks";
		if (uri.startsWith("/admin/standings")) return "standings";
		if (uri.startsWith("/admin/info-graphics")) return "info-graphics";
		if (uri.startsWith("/admin/import")) return "import";
		if (uri.startsWith("/admin/gt7-sync")) return "gt7-sync";
		if (uri.startsWith("/admin/community-links")) return "community-links";
		if (uri.startsWith("/admin/generate")) return "generate";
		if (uri.startsWith("/admin/music")) return "music";
		if (uri.startsWith("/admin/backup")) return "backup";
		if (uri.startsWith("/admin/data-audit")) return "data-audit";
		return null;
	}
}
