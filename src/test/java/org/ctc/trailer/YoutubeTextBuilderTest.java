package org.ctc.trailer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.ctc.admin.dto.MatchdayGraphicData;
import org.ctc.domain.model.MusicTrack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class YoutubeTextBuilderTest {

    @Test
    void givenMatchdayPlan_whenBuild_thenTitleNamesMatchdayAndSeasonAndDescriptionEndsWithCredit() {
        // given
        var music = music("Heat Warning", "Jeremy Korpas", "Heat Warning by Jeremy Korpas, YouTube Audio Library");

        // when
        var text = YoutubeTextBuilder.build(plan(), music);

        // then
        assertThat(text.title()).isEqualTo("Matchday 3 · Season 2027 | Community Team Cup Trailer");
        assertThat(text.description()).contains("HOM vs AWY (Test Group 1): Circuit de Spa-Francorchamps · Super Formula SF23 '23 (races 1 & 2)");
        assertThat(text.description().strip()).endsWith("Music: Heat Warning by Jeremy Korpas, YouTube Audio Library");
    }

    @Test
    void givenMusicWithoutCredit_whenBuild_thenFallsBackToTitleAndArtist() {
        // when
        var text = YoutubeTextBuilder.build(plan(), music("Test Run", "Jeremy Korpas", null));

        // then
        assertThat(text.description().strip()).endsWith("Music: Test Run by Jeremy Korpas");
        assertThat(text.asFile()).startsWith("Title: Matchday 3").contains("\n\nDescription:\n");
    }

    @ParameterizedTest
    @CsvSource({
            "Groove Tube, YT Audio Library, 'Groove Tube by Audio Hertz, YT Audio Library'",
            "Tube, YouTube Audio Library, 'Tube by Audio Hertz, YouTube Audio Library'",
            "Tube, 'TUBE (Audio Hertz)', TUBE (Audio Hertz)",
            "What? (Live), 'What? (Live) from YouTube', What? (Live) from YouTube"})
    void givenCredit_whenBuild_thenItFollowsTitleAndArtistUnlessItNamesTheTitle(String title, String credit, String expected) {
        // when
        var text = YoutubeTextBuilder.build(plan(), music(title, "Audio Hertz", credit));

        // then
        assertThat(text.description().strip()).endsWith("Music: " + expected);
    }

    @Test
    void givenPhaseWithoutGroups_whenBuild_thenThePairingStandsAlone() {
        // when
        var text = YoutubeTextBuilder.build(plan(null), music("Test Run", "Jeremy Korpas", null));

        // then
        assertThat(text.description()).contains("HOM vs AWY: Circuit de Spa-Francorchamps");
    }

    private static TrailerPlan plan() {
        return plan("Test Group 1");
    }

    @Test
    void givenOnlyRaceOfAPairing_whenBuild_thenItHasNoNumber() {
        // when
        var text = YoutubeTextBuilder.build(plan(null, List.of()), music("Test title", "Test artist", null));

        // then
        assertThat(text.description()).contains("Super Formula SF23 '23\n").doesNotContain("(race");
    }

    private static TrailerPlan plan(String group) {
        return plan(group, List.of(1, 2));
    }

    private static TrailerPlan plan(String group, List<Integer> numbers) {
        var scene = new TrailerRaceScene(UUID.randomUUID(), "HOM vs AWY", "Home", "Away", null, null, numbers, null,
                UUID.randomUUID(), "Circuit de Spa-Francorchamps", "SPA", UUID.randomUUID(), "Super Formula SF23 '23", null, null, org.ctc.domain.model.RaceDistanceUnit.LAPS, group);
        var overview = new MatchdayGraphicData("Matchday 3", "Season 2027", "2027", null, null, List.of());
        return new TrailerPlan(new TrailerScope.MatchdayScope(UUID.randomUUID()), "Matchday 3", "Season 2027", overview, List.of(scene),
                List.of(), Set.of());
    }

    private static MusicTrack music(String title, String artist, String credit) {
        var track = new MusicTrack();
        track.setTitle(title);
        track.setArtist(artist);
        track.setCredit(credit);
        return track;
    }
}
