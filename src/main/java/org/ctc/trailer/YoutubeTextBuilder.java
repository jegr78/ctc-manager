package org.ctc.trailer;

import java.util.regex.Pattern;
import org.ctc.domain.model.MusicTrack;

/** Suggested YouTube title and description for a trailer; the description ends with the music credit. */
public final class YoutubeTextBuilder {

    private YoutubeTextBuilder() {
    }

    public record YoutubeText(String title, String description) {
        public String asFile() {
            return "Title: " + title + "\n\nDescription:\n" + description;
        }
    }

    public static YoutubeText build(TrailerPlan plan, MusicTrack music) {
        String title = plan.title() + " · " + plan.seasonLabel() + " | Community Team Cup Trailer";
        var description = new StringBuilder()
                .append(plan.title()).append(" of ").append(plan.seasonLabel()).append(" in the Community Team Cup.\n\n");
        for (var race : plan.races()) {
            description.append(race.pairingLabel()).append(race.groupName() == null ? "" : " (" + race.groupName() + ")").append(": ").append(race.trackName()).append(" · ").append(race.carName())
                    .append(" (").append(race.legNumbers().size() == 1 ? "race " : "races ")
                    .append(String.join(" & ", race.legNumbers().stream().map(String::valueOf).toList())).append(")\n");
        }
        description.append("\nGame on!\n\nMusic: ").append(musicLine(music)).append("\n");
        return new YoutubeText(title, description.toString());
    }

    /** Title and artist followed by the credit; a credit that already names the title stands alone. */
    private static String musicLine(MusicTrack music) {
        String credit = music.getCredit();
        String track = music.getTitle() + " by " + music.getArtist();
        if (credit == null || credit.isBlank()) return track;
        boolean namesTitle = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(music.getTitle()) + "(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(credit).find();
        return namesTitle ? credit : track + ", " + credit;
    }
}
