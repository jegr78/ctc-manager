package org.ctc.sitegen;

import java.util.Locale;
import org.ctc.domain.model.Matchday;
import org.springframework.stereotype.Component;

/** Names matchdays on public pages. */
@Component
public class MatchdayTitles {

    /** The matchday's name: its label, with the group when the label does not name it. */
    public String matchdayTitle(Matchday matchday) {
        return labelNamesGroup(matchday) ? matchday.getLabel() : matchday.getLabel() + " · " + matchday.getGroup().getName();
    }

    /** True without a group; otherwise the group must appear as whole words, because "A" is part of every "Matchday". */
    private static boolean labelNamesGroup(Matchday matchday) {
        return matchday.getGroup() == null || words(matchday.getLabel()).contains(words(matchday.getGroup().getName()));
    }

    private static String words(String text) {
        return " " + text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip() + " ";
    }
}
