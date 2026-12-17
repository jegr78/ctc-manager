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
     */
    public String matchdayFile(Matchday matchday) {
        var name = slugify(matchday.getLabel());
        if (matchday.getGroup() != null) {
            name = withPart(name, slugify(matchday.getGroup().getName()));
        }
        var phase = matchday.getPhase();
        if (phase != null && phase.getPhaseType() != PhaseType.REGULAR) {
            name = withPart(name, phase.getPhaseType().name().toLowerCase(Locale.ROOT));
        }
        return name + ".html";
    }

    private static String withPart(String name, String part) {
        return part.isEmpty() || name.contains(part) ? name : name + "-" + part;
    }
}
