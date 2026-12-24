package org.ctc.sitegen;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.springframework.stereotype.Component;

/** Spring-injected slug utility that normalises team/season names into stable URL slugs. */
@Component
public class SiteSlugger {

    private static final Comparator<Matchday> CREATED = Comparator
            .comparing(Matchday::getCreatedAt, Comparator.nullsFirst(Comparator.<LocalDateTime>naturalOrder()))
            .thenComparing(Matchday::getId, Comparator.nullsFirst(Comparator.<UUID>naturalOrder()));

    public String slugify(String input) {
        return input.toLowerCase()
                .replaceAll("[äÄ]", "ae").replaceAll("[öÖ]", "oe").replaceAll("[üÜ]", "ue").replaceAll("ß", "ss")
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-|-$", "");
    }

    /**
     * The file name of a matchday page below {@code season/<season>/matchday/}. Generated matchdays repeat
     * labels per group and phase, so the group and a non-regular phase type are added unless the label contains them.
     * A label can contain a short group name inside another word. That address stays because it is published, and only
     * matchdays created later than its first holder get the group.
     */
    public String matchdayFile(Matchday matchday) {
        var published = matchdayFile(matchday, slugify(matchday.getLabel()).contains(groupSlug(matchday)));
        var distinct = matchdayFile(matchday, labelNamesGroup(matchday));
        if (published.equals(distinct)) return published;
        boolean taken = matchday.getSeason().getMatchdays().stream()
                .filter(other -> other != matchday && !Objects.equals(other.getId(), matchday.getId()))
                .filter(other -> matchdayFile(other, slugify(other.getLabel()).contains(groupSlug(other))).equals(published))
                .anyMatch(other -> labelNamesGroup(other) || CREATED.compare(other, matchday) < 0);
        return taken ? distinct : published;
    }

    /** The addresses the matchday had while each group kept its own, for groups its label does not name. */
    public List<String> formerMatchdayFiles(Matchday matchday, Collection<SeasonPhaseGroup> groups) {
        if (matchday.getGroup() != null) return List.of();
        var label = slugify(matchday.getLabel());
        var file = matchdayFile(matchday);
        return groups.stream().filter(group -> !label.contains(slugify(group.getName()))).map(group -> label + "-" + slugify(group.getName()) + file.substring(label.length())).toList();
    }

    /** The matchday's name on public pages: its label, with the group when the label does not name it. */
    public String matchdayTitle(Matchday matchday) {
        return labelNamesGroup(matchday) ? matchday.getLabel() : matchday.getLabel() + " · " + matchday.getGroup().getName();
    }

    private String matchdayFile(Matchday matchday, boolean groupInLabel) {
        var name = slugify(matchday.getLabel());
        if (!groupInLabel) name += "-" + groupSlug(matchday);
        var phase = matchday.getPhase();
        if (phase != null && phase.getPhaseType() != PhaseType.REGULAR) {
            var type = phase.getPhaseType().name().toLowerCase(Locale.ROOT);
            if (!name.contains(type)) name += "-" + type;
        }
        return name + ".html";
    }

    /** True without a group; otherwise the group must appear as whole words, because "A" is part of every "Matchday". */
    private boolean labelNamesGroup(Matchday matchday) {
        var group = groupSlug(matchday);
        return group.isEmpty() || ("-" + slugify(matchday.getLabel()) + "-").contains("-" + group + "-");
    }

    private String groupSlug(Matchday matchday) {
        return matchday.getGroup() == null ? "" : slugify(matchday.getGroup().getName());
    }
}
