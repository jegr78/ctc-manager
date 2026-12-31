package org.ctc.admin.dto;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.ctc.domain.model.RosterRequestStatus;

/**
 * What the page of the roster requests shows.
 *
 * @param seasonId null for all seasons
 * @param status   only for decided requests, null for all
 * @param teamId   only for decided requests, null for all
 * @param page     the page of the decided requests as it stands in the address, counted from 0
 */
public record RosterRequestFilter(UUID seasonId, RosterRequestStatus status, UUID teamId, String page) {

	/** Far beyond any real page and small enough for the row offset of the database query. */
	private static final int MAX_PAGE = 1_000_000;

	public static RosterRequestFilter ofSeason(UUID seasonId) {
		return new RosterRequestFilter(seasonId, null, null, null);
	}

	public RosterRequestFilter withSeason(UUID season) {
		return new RosterRequestFilter(season, status, teamId, page);
	}

	public RosterRequestFilter withPage(int number) {
		return new RosterRequestFilter(seasonId, status, teamId, String.valueOf(number));
	}

	/** The first page for anything that is no page number. */
	public int pageNumber() {
		try {
			return page == null ? 0 : Math.clamp(Integer.parseInt(page), 0, MAX_PAGE);
		} catch (NumberFormatException invalid) {
			return 0;
		}
	}

	/** The parameters that lead back to the same view. An empty season means all of them, a missing one the active season. */
	public Map<String, String> parameters() {
		var parameters = new LinkedHashMap<String, String>();
		parameters.put("seasonId", seasonId == null ? "" : seasonId.toString());
		if (status != null) parameters.put("status", status.name());
		if (teamId != null) parameters.put("teamId", teamId.toString());
		if (pageNumber() > 0) parameters.put("page", String.valueOf(pageNumber()));
		return parameters;
	}
}
