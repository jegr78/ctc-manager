package org.ctc.admin.service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.discord.service.AccountSuggestions;
import org.ctc.discord.service.AccountSuggestions.Wanted;
import org.ctc.discord.service.GuildMemberDirectory;
import org.ctc.discord.service.GuildMemberNames;
import org.ctc.discord.service.RoleReport;
import org.ctc.discord.service.TeamRoleService;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.service.DriverAccountService;
import org.ctc.domain.service.DriverService;
import org.springframework.stereotype.Service;

/** Prepares the Discord accounts of drivers for the admin pages and links them. It asks Discord, so call it outside a transaction. */
@Service
@RequiredArgsConstructor
public class DriverAccountAdminService {

	private final DriverService driverService;
	private final DriverRepository drivers;
	private final DriverAccountService accounts;
	private final TeamRoleService roles;
	private final GuildMemberDirectory directory;
	private final GuildMemberNames memberNames;
	private final AccountSuggestions suggestions;

	/**
	 * The account on the page of a driver.
	 *
	 * @param stored  the linked account, empty without one
	 * @param value   what the field holds: the linked account or the suggested one
	 * @param hint    where the value comes from or why there is no suggestion, null for nothing to say
	 * @param playing whether the driver is in a roster of the active season
	 */
	public record AccountView(String stored, String value, String hint, boolean notOnDiscord, boolean playing) {
		public boolean linked() { return !stored.isEmpty(); }

		public boolean roleButton() { return linked() && playing; }
	}

	public AccountView view(UUID driverId) {
		var driver = driverService.findDetailById(driverId);
		var place = driver.getSeasonDrivers().stream().filter(row -> row.getSeason().isActive() && row.isInRoster()).findFirst();
		String account = driver.getDiscordUserId();
		if (account != null) {
			String name = memberNames.of(List.of(account)).get(account);
			return new AccountView(account, account, name == null ? null : "Linked with " + name, false, place.isPresent());
		}
		if (driver.isNotOnDiscord()) return new AccountView("", "", null, true, place.isPresent());
		var listing = directory.load();
		if (listing.problem() != null) return new AccountView("", "", listing.problem(), false, place.isPresent());
		var wanted = Wanted.of(driver, place.map(DriverAccountAdminService::roles).orElse(Set.of()));
		var suggested = suggestions.suggest(Map.of(driverId, wanted), listing.members(), linked()).get(driverId);
		return suggested == null ? new AccountView("", "", null, false, place.isPresent())
				: new AccountView("", suggested.userId(), "Suggested by name: " + suggested.label() + ". Check it, then save", false, place.isPresent());
	}

	/** Stores or clears the account and lets the role follow. Throws BusinessRuleException when the account cannot be linked. */
	public RoleReport change(UUID driverId, String userId, String shown) {
		var previous = accounts.change(driverId, userId, shown);
		boolean cleared = userId == null || userId.isBlank();
		if (previous.isEmpty() && (cleared || Objects.equals(userId.strip(), shown))) return new RoleReport(List.of(), List.of());
		return roles.relink(driverId, previous.orElse(null));
	}

	public void markNotOnDiscord(UUID driverId, boolean marked) { accounts.markNotOnDiscord(driverId, marked); }

	public RoleReport giveRole(UUID driverId) { return roles.give(driverId); }

	private Set<String> linked() { return drivers.findLinkedDiscordUserIds(); }

	private static Set<String> roles(SeasonDriver registration) {
		return TeamRoleService.roleIds(registration.getSeason(), registration.getTeam());
	}
}
