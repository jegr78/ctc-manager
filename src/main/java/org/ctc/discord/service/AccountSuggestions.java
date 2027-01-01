package org.ctc.discord.service;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.dataimport.DriverNameComparison;
import org.ctc.dataimport.DriverNameComparison.Core;
import org.ctc.discord.service.GuildMemberDirectory.Member;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PsnAlias;
import org.ctc.domain.repository.TeamRepository;
import org.springframework.stereotype.Service;

/** Finds the Discord account a driver probably has, by name and team role. It only suggests and links nothing. */
@Service
@RequiredArgsConstructor
public class AccountSuggestions {

    private static final double SIMILAR = 0.8;

    private final DriverNameComparison names;
    private final TeamRepository teams;

    /** The names of a driver and the roles of his organisation. */
    public record Wanted(Set<String> names, Set<String> roleIds) {
        public Wanted {
            names = Set.copyOf(names);
            roleIds = Set.copyOf(roleIds);
        }

        public static Wanted of(Driver driver, Set<String> roleIds) {
            return new Wanted(Stream.concat(Stream.of(driver.getPsnId(), driver.getNickname()), driver.getAliases().stream().map(PsnAlias::getAlias))
                    .collect(Collectors.toUnmodifiableSet()), roleIds);
        }
    }

    public record Ranked(Member member, boolean similar) {}

    private record Named(Member member, List<Core> cores) {}

    /** How well a member fits, best last. */
    private enum Fit { NONE, EQUAL_WITHOUT_ROLE, SIMILAR_WITH_ROLE, EQUAL_WITH_ROLE }

    /**
     * The one member who fits best, for each key that has exactly one. Two keys never get the same member: the better
     * fit wins, and equal ones get none.
     *
     * @param linked the accounts that belong to a driver already
     */
    public <K> Map<K, Member> suggest(Map<K, Wanted> wanted, List<Member> members, Set<String> linked) {
        if (wanted.isEmpty() || members.isEmpty()) return Map.of();
        var tags = tags();
        var free = members.stream().filter(member -> !linked.contains(member.userId())).map(member -> new Named(member, cores(member.names(), tags))).toList();
        var best = new HashMap<K, Member>();
        var fits = new HashMap<K, Fit>();
        wanted.forEach((key, who) -> {
            var cores = cores(who.names(), tags);
            var fitting = free.stream().collect(Collectors.groupingBy(named -> fit(cores, who.roleIds(), named)));
            for (var fit : List.of(Fit.EQUAL_WITH_ROLE, Fit.SIMILAR_WITH_ROLE, Fit.EQUAL_WITHOUT_ROLE)) {
                var found = fitting.getOrDefault(fit, List.of());
                if (found.isEmpty()) continue;
                if (found.size() == 1) {
                    best.put(key, found.getFirst().member());
                    fits.put(key, fit);
                }
                break;
            }
        });
        var suggested = new HashMap<K, Member>();
        best.forEach((key, member) -> {
            boolean contested = best.entrySet().stream().anyMatch(other -> !other.getKey().equals(key)
                    && other.getValue().userId().equals(member.userId()) && fits.get(other.getKey()).compareTo(fits.get(key)) >= 0);
            if (!contested) suggested.put(key, member);
        });
        return suggested;
    }

    /** What the admin reads beside a filled in suggestion. */
    public static String hint(Member suggested, Set<String> roleIds) {
        boolean role = suggested.roleIds().stream().anyMatch(roleIds::contains);
        return "Suggested by name: " + suggested.label() + (role ? "" : ", who does not have the role of the team") + ". Check it";
    }

    /** All members, those with a similar name first, then by name. */
    public List<Ranked> bySimilarity(Wanted wanted, List<Member> members) {
        var tags = tags();
        var cores = cores(wanted.names(), tags);
        var scores = new HashMap<String, Double>();
        members.forEach(member -> scores.put(member.userId(), score(cores, cores(member.names(), tags))));
        return members.stream().sorted(Comparator.comparing((Member member) -> -relevant(scores.get(member.userId())))
                        .thenComparing(Member::displayName, String.CASE_INSENSITIVE_ORDER).thenComparing(Member::userId))
                .map(member -> new Ranked(member, relevant(scores.get(member.userId())) > 0)).toList();
    }

    private static double relevant(double score) {
        return score >= SIMILAR ? score : 0;
    }

    private Fit fit(List<Core> wanted, Set<String> roleIds, Named named) {
        double score = score(wanted, named.cores());
        boolean role = named.member().roleIds().stream().anyMatch(roleIds::contains);
        if (score >= 1) return role ? Fit.EQUAL_WITH_ROLE : Fit.EQUAL_WITHOUT_ROLE;
        return role && score >= SIMILAR ? Fit.SIMILAR_WITH_ROLE : Fit.NONE;
    }

    private double score(List<Core> wanted, List<Core> known) {
        return wanted.stream().flatMap(first -> known.stream().map(second -> names.compare(first, second).score())).max(Double::compare).orElse(0.0);
    }

    private Set<String> tags() {
        return DriverNameComparison.tags(teams.findAll());
    }

    private static List<Core> cores(Collection<String> names, Set<String> tags) {
        return names.stream().map(name -> DriverNameComparison.core(name, tags)).filter(core -> !core.name().isEmpty()).toList();
    }
}
