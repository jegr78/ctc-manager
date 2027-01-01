package org.ctc.discord.service;

import static org.springframework.util.StringUtils.hasText;

import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.exception.DiscordAuthException;
import org.ctc.discord.exception.DiscordMissingPermissionsException;
import org.ctc.discord.exception.DiscordNotFoundException;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupTargetRules;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamPersonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.DriverOrganisationRule;
import org.ctc.domain.service.RosterMoved;
import org.ctc.integration.OutboundPolicy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Lets the Discord role of a team follow the roster of the active season. It judges the stored state, calls Discord
 * outside any transaction and never throws for a refusal of Discord. Logs name drivers by ID only.
 */
@Slf4j
@Service
public class TeamRoleService {

    private final RosterMoves moves;
    private final DriverRepository drivers;
    private final SeasonRepository seasons;
    private final TeamRepository teams;
    private final SeasonDriverRepository registrations;
    private final SeasonTeamPersonRepository people;
    private final DriverOrganisationRule organisations;
    private final DiscordGlobalConfigRepository configs;
    private final DiscordRestClient discord;
    private final OutboundPolicy outbound;
    private final ImportLockService imports;
    private final EntityManager entityManager;
    private final TransactionTemplate reading;
    /** One run at a time, so the last change of a roster also decides about the role. */
    private final ReentrantLock running = new ReentrantLock();

    public TeamRoleService(RosterMoves moves, DriverRepository drivers, SeasonRepository seasons, TeamRepository teams,
                           SeasonDriverRepository registrations, SeasonTeamPersonRepository people, DriverOrganisationRule organisations,
                           DiscordGlobalConfigRepository configs, DiscordRestClient discord, OutboundPolicy outbound, ImportLockService imports,
                           EntityManager entityManager, PlatformTransactionManager transactions) {
        this.moves = moves;
        this.drivers = drivers;
        this.seasons = seasons;
        this.teams = teams;
        this.registrations = registrations;
        this.people = people;
        this.organisations = organisations;
        this.configs = configs;
        this.discord = discord;
        this.outbound = outbound;
        this.imports = imports;
        this.entityManager = entityManager;
        this.reading = new TransactionTemplate(transactions);
        this.reading.setReadOnly(true);
    }

    private static final long WAIT_SECONDS = 60;

    private record TeamRole(String team, String roleId) {}

    /**
     * What to do with one account.
     *
     * @param who       the driver or his earlier account, in words
     * @param earlier   whether it is an account the driver no longer has
     * @param driverId  for the log
     * @param account   null without one
     * @param give      null for no role to give; its {@code roleId} is null for a team without one
     * @param take      the roles of the organisation to remove
     * @param leaves    the team the admin reads about when there is nothing to remove, null without a removal
     * @param contact   whether the account belongs to a person of that organisation
     */
    private record Step(String who, boolean earlier, String psnId, UUID driverId, String account, TeamRole give, List<TeamRole> take, String leaves, boolean contact) {}

    /** The server with the roles that belong to management or staff. */
    private record Server(String guildId, String managerRoleId, Set<String> reserved) {}

    /** Gives and removes roles for the roster moves of this web request. */
    public RoleReport applyMoves() {
        var drained = moves.drain();
        if (drained.isEmpty()) return new RoleReport(List.of(), List.of());
        return run(drained.stream().<Supplier<List<Step>>>map(move -> () -> afterMove(move)).toList());
    }

    /** Takes the roles from the account a driver had before, null without one, and gives his present one the role. */
    public RoleReport relink(UUID driverId, String previousUserId) {
        return run(List.of(() -> afterRelink(driverId, previousUserId)));
    }

    /** Gives the driver the role of his team in the active season. */
    public RoleReport give(UUID driverId) {
        return relink(driverId, null);
    }

    /** {@link #give(UUID)} for several drivers in one run, which ends at the first failure that would hit the others too. */
    public RoleReport give(Collection<UUID> driverIds) {
        return run(driverIds.stream().<Supplier<List<Step>>>map(driverId -> () -> afterRelink(driverId, null)).toList());
    }

    private List<Step> afterMove(RosterMoved move) {
        var season = seasons.findById(move.seasonId()).filter(Season::isActive).orElse(null);
        if (season == null) return List.of();
        var driver = current(move.driverId());
        var registration = inRoster(season, driver);
        var left = move.leftTeamId() == null ? null : teams.findById(move.leftTeamId()).orElse(null);
        boolean leaves = left != null && (registration == null || !organisations.sameEntrant(season, registration.getTeam(), left));
        if (registration == null && !leaves) return List.of();
        var give = registration == null ? null : roleOf(registration.getTeam());
        return List.of(step(driver.getPsnId(), false, driver, driver.getDiscordUserId(), give, leaves ? left : null, season));
    }

    private List<Step> afterRelink(UUID driverId, String previousUserId) {
        var season = seasons.findByActiveTrue().orElse(null);
        if (season == null) return List.of();
        var driver = current(driverId);
        var registration = inRoster(season, driver);
        if (registration == null) return List.of();
        var steps = new ArrayList<Step>();
        if (previousUserId != null) {
            steps.add(step("The earlier Discord account of " + driver.getPsnId(), true, driver, previousUserId, null, registration.getTeam(), season));
        }
        if (previousUserId == null || driver.getDiscordUserId() != null) {
            steps.add(step(driver.getPsnId(), false, driver, driver.getDiscordUserId(), roleOf(registration.getTeam()), null, season));
        }
        return steps;
    }

    private Step step(String who, boolean earlier, Driver driver, String account, TeamRole give, Team left, Season season) {
        var organisation = left == null ? List.<Team>of() : organisation(season, left);
        var take = new LinkedHashMap<String, TeamRole>();
        for (var team : organisation) {
            String role = team.getDiscordRoleId();
            if (hasText(role) && (give == null || !role.equals(give.roleId()))) take.putIfAbsent(role, new TeamRole(team.getShortName(), role));
        }
        boolean contact = left != null && people.findBySeasonTeamSeasonIdOrderBySortIndexAsc(season.getId()).stream()
                .filter(person -> account != null && account.equals(person.getDiscordUserId()))
                .anyMatch(person -> organisation.stream().anyMatch(team -> LineupTargetRules.sameOrganisation(team, person.getSeasonTeam().getTeam())));
        return new Step(who, earlier, driver.getPsnId(), driver.getId(), account, give, List.copyOf(take.values()),
                left == null ? null : left.getParentOrSelf().getShortName(), contact);
    }

    /** The roles of the team's organisation in the season. */
    public static Set<String> roleIds(Season season, Team team) {
        return organisation(season, team).stream().map(Team::getDiscordRoleId).filter(role -> hasText(role)).collect(Collectors.toUnmodifiableSet());
    }

    /** The main team and sub-teams of the team, and those of its successor in the season. */
    private static List<Team> organisation(Season season, Team left) {
        return Stream.of(left, season.activeTeam(left)).map(Team::getParentOrSelf)
                .flatMap(main -> Stream.concat(Stream.of(main), main.getSubTeams().stream())).distinct().toList();
    }

    private static TeamRole roleOf(Team team) {
        boolean inherited = !hasText(team.getDiscordRoleId()) && team.getParentTeam() != null && hasText(team.getParentTeam().getDiscordRoleId());
        return new TeamRole((inherited ? team.getParentTeam() : team).getShortName(), team.getEffectiveDiscordRoleId());
    }

    private Driver current(UUID driverId) {
        var driver = drivers.findById(driverId).orElseThrow(() -> new EntityNotFoundException("Driver", driverId));
        entityManager.refresh(driver);
        return driver;
    }

    private SeasonDriver inRoster(Season season, Driver driver) {
        var registration = registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId()).orElse(null);
        if (registration == null) return null;
        entityManager.refresh(registration);
        return registration.isInRoster() ? registration : null;
    }

    /** Reads what to do for each driver right before his calls, because a run can wait for Discord. */
    private RoleReport run(List<Supplier<List<Step>>> plans) {
        boolean first = first();
        boolean admitted = imports.tryEnterWriter();
        try {
            var run = new Run(first && admitted && outbound.isEnabled() ? reading.execute(status -> server()) : null);
            for (var plan : plans) {
                var steps = new ArrayList<Step>();
                reading.executeWithoutResult(status -> steps.addAll(plan.get()));
                steps.forEach(run::apply);
            }
            return run.report();
        } finally {
            if (admitted) imports.exitWriter();
            if (first) running.unlock();
        }
    }

    private boolean first() {
        try {
            return running.tryLock(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private Server server() {
        var config = configs.findFirstByOrderByIdAsc();
        if (config == null || !hasText(config.getGuildId())) return null;
        var reserved = new HashSet<String>();
        reserved.add(config.getGuildId());
        if (hasText(config.getTeamManagerRoleId())) reserved.add(config.getTeamManagerRoleId());
        if (hasText(config.getIncidentStaffRoleIds())) reserved.addAll(Arrays.asList(config.getIncidentStaffRoleIds().strip().split("[,\\s]+")));
        return new Server(config.getGuildId(), config.getTeamManagerRoleId(), Set.copyOf(reserved));
    }

    @FunctionalInterface
    private interface Call {
        void run() throws DiscordApiException;
    }

    /** One pass over the steps. It stops calling Discord after a failure that would hit the next call too. */
    private final class Run {
        private final Server server;
        private final Set<String> notes = new LinkedHashSet<>();
        private final Set<String> warnings = new LinkedHashSet<>();
        private boolean stopped;

        private Run(Server server) {
            this.server = server;
            this.stopped = server == null;
        }

        private RoleReport report() {
            return new RoleReport(List.copyOf(notes), List.copyOf(warnings));
        }

        private void apply(Step step) {
            if (step.account() == null) {
                notes.add(step.who() + " has no Discord account here. No role was changed");
                return;
            }
            if (step.give() != null) give(step);
            if (step.leaves() != null) take(step);
        }

        private void give(Step step) {
            var role = step.give();
            if (role.roleId() == null) {
                warnings.add(role.team() + " has no Discord role. Choose it on the team page");
            } else if (touchable(step, role) && call(step, role.team(), () -> discord.addMemberRole(server.guildId(), step.account(), role.roleId()))) {
                notes.add(step.who() + " has the Discord role of " + role.team());
            }
        }

        private void take(Step step) {
            if (stopped) {
                unchanged(step);
                return;
            }
            var held = new HashSet<String>();
            if (!call(step, step.leaves(), () -> held.addAll(discord.fetchMemberRoleIds(server.guildId(), step.account())))) return;
            var roles = step.take().stream().filter(role -> held.contains(role.roleId())).toList();
            if (roles.isEmpty()) notes.add(step.who() + " did not have the Discord role of " + step.leaves());
            for (var role : roles) {
                if (step.contact() || held.contains(server.managerRoleId()) && !role.roleId().equals(server.managerRoleId())) {
                    warnings.add(step.who() + " keeps the Discord role of " + role.team() + ", because the account belongs to a team manager or contact");
                } else if (touchable(step, role) && call(step, role.team(), () -> discord.removeMemberRole(server.guildId(), step.account(), role.roleId()))) {
                    notes.add(step.who() + " no longer has the Discord role of " + role.team());
                }
            }
        }

        private boolean touchable(Step step, TeamRole role) {
            if (stopped) {
                unchanged(step);
                return false;
            }
            if (!server.reserved().contains(role.roleId())) return true;
            warnings.add("The Discord role of " + role.team() + " is also a management or staff role. It was not changed");
            return false;
        }

        private boolean call(Step step, String team, Call call) {
            try {
                call.run();
                return true;
            } catch (DiscordApiException failure) {
                log.warn("The team role of driver {} was not changed: category={}", step.driverId(), failure.category());
                switch (failure) {
                    case DiscordNotFoundException gone when gone.isUnknownMember() ->
                            warnings.add((step.earlier() ? step.who() : "The Discord account of " + step.psnId()) + " is not on the server");
                    case DiscordNotFoundException _ -> warnings.add("The Discord role of " + team + " no longer exists. Choose another on the team page");
                    case DiscordMissingPermissionsException _ -> forbidden(step, team);
                    case DiscordAuthException refused when refused.isMissingAccess() -> forbidden(step, team);
                    default -> {
                        stopped = true;
                        unchanged(step);
                    }
                }
                return false;
            }
        }

        private void forbidden(Step step, String team) {
            if (step.earlier()) unchanged(step);
            warnings.add("The bot may not change the Discord role of " + team + ". Check \"Manage Roles\" and the position of its role");
        }

        private void unchanged(Step step) {
            warnings.add(step.earlier()
                    ? step.who() + ", ID " + step.account() + ", may still have the Discord role of " + step.leaves() + ". Remove it in Discord"
                    : "The Discord role of " + step.psnId() + " was not changed. Change it in Discord");
        }
    }
}
