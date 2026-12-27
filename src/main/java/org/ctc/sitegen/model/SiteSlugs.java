package org.ctc.sitegen.model;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.domain.model.SiteSlug;

/**
 * The address names of all profile pages for one site generation: the stored slugs of the teams, the slugs several teams
 * shared before slugs were stored, and the ID of a driver, because his PSN ID can change.
 */
public record SiteSlugs(Map<UUID, String> teams, List<SharedSlug> shared) {

	public SiteSlugs {
		teams = Map.copyOf(teams);
		shared = List.copyOf(shared);
		teams.values().forEach(SiteSlugs::requireFormat);
		shared.forEach(s -> requireFormat(s.slug()));
	}

	public String team(UUID teamId) {
		String slug = teams.get(teamId);
		if (slug == null) {
			throw new MissingSlugException("No site slug allocated for team " + teamId);
		}
		return slug;
	}

	public static String driver(UUID driverId) {
		return driverId.toString();
	}

	private static void requireFormat(String slug) {
		if (!SiteSlug.FORMAT.matcher(slug).matches()) {
			throw new IllegalStateException("Invalid stored site slug: " + slug);
		}
	}

	/** Thrown for a team created after the slugs of this generation were allocated. */
	public static class MissingSlugException extends IllegalStateException {

		public MissingSlugException(String message) {
			super(message);
		}
	}

	/** A slug whose URL now leads to every team that shared it. */
	public record SharedSlug(String slug, List<UUID> memberIds) {

		public SharedSlug {
			memberIds = List.copyOf(memberIds);
		}
	}
}
