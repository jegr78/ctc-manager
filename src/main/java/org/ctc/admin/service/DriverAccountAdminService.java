package org.ctc.admin.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.DriverAccountsForm;
import org.ctc.discord.service.AccountSuggestions;
import org.ctc.discord.service.AccountSuggestions.Ranked;
import org.ctc.discord.service.AccountSuggestions.Wanted;
import org.ctc.discord.service.GuildMemberDirectory;
import org.ctc.discord.service.GuildMemberDirectory.Member;
import org.ctc.discord.service.GuildMemberNames;
import org.ctc.discord.service.RoleReport;
import org.ctc.discord.service.TeamRoleService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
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
	private final SeasonRepository seasons;
	private final SeasonDriverRepository registrations;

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

	/** {@code open} counts the drivers without an account and without the mark. */
	public record TeamChoice(UUID id, String label, int open) {}

	public record MemberChoice(String value, String label) {}

	/**
	 * One driver without an account.
	 *
	 * @param suggested the user ID to select, null without a suggestion
	 */
	public record Row(UUID driverId, String psnId, String nickname, List<MemberChoice> similar, List<MemberChoice> others, String suggested) {}

	/** {@code problem} says why there is nothing to choose from, null if there is. */
	public record TeamPage(List<TeamChoice> teams, UUID teamId, List<Row> rows, String problem) {
		public boolean selectable() { return problem == null && !rows.isEmpty(); }
	}

	/** @param refusals why a driver of the page was not linked, by his ID as text */
	public record TeamOutcome(String message, RoleReport roles, Map<String, String> refusals) {}

	/** The drivers of one organisation in the active season who need an account, of the first one with any without a choice. */
	public TeamPage teamPage(UUID teamId) {
		var season = seasons.findByActiveTrue().orElse(null);
		if (season == null) return new TeamPage(List.of(), null, List.of(), "There is no active season");
		var open = openByTeam(season);
		var choices = open.entrySet().stream().map(entry -> new TeamChoice(entry.getKey().getId(), entry.getKey().getShortName(), entry.getValue().size())).toList();
		var shown = open.keySet().stream().filter(team -> team.getId().equals(teamId)).findFirst()
				.or(() -> open.keySet().stream().filter(team -> !open.get(team).isEmpty()).findFirst()).orElse(null);
		if (shown == null) return new TeamPage(choices, null, List.of(), null);
		var waiting = open.get(shown);
		if (waiting.isEmpty()) return new TeamPage(choices, shown.getId(), List.of(), null);
		var listing = directory.load();
		var roleIds = TeamRoleService.roleIds(season, shown);
		var linked = linked();
		var wanted = waiting.stream().collect(Collectors.toMap(Driver::getId, driver -> Wanted.of(driver, roleIds)));
		var suggested = suggestions.suggest(wanted, listing.members(), linked);
		var members = listing.members().stream().filter(member -> !linked.contains(member.userId()))
				.filter(member -> member.roleIds().stream().anyMatch(roleIds::contains)).toList();
		return new TeamPage(choices, shown.getId(), waiting.stream().map(driver -> row(driver, wanted.get(driver.getId()), members, suggested.get(driver.getId()))).toList(),
				listing.problem());
	}

	private Row row(Driver driver, Wanted wanted, List<Member> members, Member suggested) {
		var offered = suggested == null || members.contains(suggested) ? members : Stream.concat(Stream.of(suggested), members.stream()).toList();
		var ranked = suggestions.bySimilarity(wanted, offered).stream()
				.collect(Collectors.partitioningBy(Ranked::similar, Collectors.mapping(each -> new MemberChoice(each.member().userId(), each.member().label()), Collectors.toList())));
		return new Row(driver.getId(), driver.getPsnId(), driver.getNickname(), ranked.get(true), ranked.get(false), suggested == null ? null : suggested.userId());
	}

	/** Every main team of the season's roster with its drivers who have neither an account nor the mark, both by name. */
	private Map<Team, List<Driver>> openByTeam(Season season) {
		var open = new TreeMap<Team, List<Driver>>(Comparator.comparing(Team::getShortName, String.CASE_INSENSITIVE_ORDER).thenComparing(Team::getId));
		registrations.findBySeasonId(season.getId()).stream().filter(SeasonDriver::isInRoster).forEach(row -> {
			var drivers = open.computeIfAbsent(season.activeTeam(row.getTeam()).getParentOrSelf(), ignored -> new ArrayList<>());
			if (row.getDriver().getDiscordUserId() == null && !row.getDriver().isNotOnDiscord()) drivers.add(row.getDriver());
		});
		open.values().forEach(drivers -> drivers.sort(Comparator.comparing(Driver::getPsnId, String.CASE_INSENSITIVE_ORDER)));
		return open;
	}

	/** Stores each choice on its own, so a refused one stops no other, then lets the roles follow in one run. */
	public TeamOutcome linkTeam(DriverAccountsForm form) {
		var open = seasons.findByActiveTrue().map(season -> openByTeam(season).entrySet().stream().filter(entry -> entry.getKey().getId().equals(form.getTeamId()))
				.flatMap(entry -> entry.getValue().stream()).map(Driver::getId).collect(Collectors.toSet())).orElse(Set.of());
		var linked = new ArrayList<UUID>();
		var warnings = new ArrayList<String>();
		var refusals = new LinkedHashMap<String, String>();
		int marked = 0;
		for (var choice : form.getAccounts().entrySet()) {
			var driverId = choice.getKey();
			if (choice.getValue() == null || choice.getValue().isBlank()) continue;
			if (!open.contains(driverId)) {
				warnings.add(driverService.findById(driverId).getPsnId() + " is not open for this team. Reload the page");
				continue;
			}
			try {
				if (DriverAccountsForm.NONE.equals(choice.getValue())) {
					accounts.markNotOnDiscord(driverId, true);
					marked++;
				} else {
					accounts.change(driverId, choice.getValue(), null);
					linked.add(driverId);
				}
			} catch (BusinessRuleException refused) {
				refusals.put(driverId.toString(), refused.getMessage());
			}
		}
		var report = linked.isEmpty() ? new RoleReport(List.of(), List.of()) : roles.give(withoutRole(linked));
		warnings.addAll(report.warnings());
		return new TeamOutcome(message(linked.size(), marked), new RoleReport(report.notes(), warnings), refusals);
	}

	/** The drivers who lack the role of their team according to the member list, all without a list. */
	private List<UUID> withoutRole(List<UUID> linked) {
		var season = seasons.findByActiveTrue().orElseThrow();
		var held = directory.load().members().stream().collect(Collectors.toMap(Member::userId, Member::roleIds));
		return linked.stream().filter(driverId -> registrations.findBySeasonIdAndDriverId(season.getId(), driverId)
				.filter(row -> held.getOrDefault(drivers.findById(driverId).orElseThrow().getDiscordUserId(), Set.of())
						.contains(Objects.requireNonNullElse(row.getTeam().getEffectiveDiscordRoleId(), ""))).isEmpty()).toList();
	}

	private static String message(int linked, int marked) {
		var parts = new ArrayList<String>();
		if (linked > 0) parts.add("Linked " + linked + (linked == 1 ? " driver" : " drivers"));
		if (marked > 0) parts.add("Marked " + marked + " as not on Discord");
		return String.join(". ", parts);
	}

	private Set<String> linked() { return drivers.findLinkedDiscordUserIds(); }

	private static Set<String> roles(SeasonDriver registration) {
		return TeamRoleService.roleIds(registration.getSeason(), registration.getTeam());
	}
}
