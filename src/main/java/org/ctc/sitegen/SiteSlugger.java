package org.ctc.sitegen;

import java.util.Locale;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseType;
import org.springframework.stereotype.Component;

/** Spring-injected slug utility that normalises team/season names into stable URL slugs. */
@Component
public class SiteSlugger {

    public String slugify(String input) {
        return input.toLowerCase()
                .replaceAll("[äÄ]", "ae").replaceAll("[öÖ]", "oe").replaceAll("[üÜ]", "ue").replaceAll("ß", "ss")
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-|-$", "");
    }

    /**
     * The file name of a matchday page below {@code season/<season>/matchday/}. Generated matchdays repeat
     * labels per group and phase, so the group and a non-regular phase type are added unless the label names them.
     * The group must appear as whole words, because a group "A" is part of every "Matchday".
     */
    public String matchdayFile(Matchday matchday) {
        var name = slugify(matchday.getLabel());
        if (matchday.getGroup() != null) {
            var group = slugify(matchday.getGroup().getName());
            if (!group.isEmpty() && !("-" + name + "-").contains("-" + group + "-")) name += "-" + group;
        }
        var phase = matchday.getPhase();
        if (phase != null && phase.getPhaseType() != PhaseType.REGULAR) {
            var type = phase.getPhaseType().name().toLowerCase(Locale.ROOT);
            if (!name.contains(type)) name += "-" + type;
        }
        return name + ".html";
    }
}
