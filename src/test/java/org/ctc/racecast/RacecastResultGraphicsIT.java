package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.ctc.TestHelper;
import org.ctc.admin.service.PlaywrightScreenshotter;
import org.ctc.admin.service.TeamCardRenderer;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.racecast.api.LiveState;
import org.ctc.racecast.api.ResultBody;
import org.ctc.racecast.repository.RacecastResultDraftRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class RacecastResultGraphicsIT {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    private static final Pattern OVERALL = Pattern.compile("Overall</td>(?:\\s*<td[^>]*>[^<]*</td>){4}\\s*<td>(\\d+)</td>");

    @MockitoBean PlaywrightScreenshotter screenshotter;
    @MockitoBean TeamCardRenderer cardRenderer;
    @Autowired RacecastResultGraphics graphics;
    @Autowired RacecastResultService results;
    @Autowired RacecastLiveService live;
    @Autowired RacecastResultDraftRepository drafts;
    @Autowired TestHelper helper;
    @Autowired RaceLineupRepository lineups;
    @Autowired RaceRepository races;
    @PersistenceContext EntityManager entityManager;
    @Value("${app.upload-dir:uploads}") String uploadDir;

    String ref;
    Race leg;
    final List<Path> created = new ArrayList<>();

    @BeforeEach
    void pairing() throws IOException {
        when(cardRenderer.render(anyString())).thenReturn(PNG);
        when(screenshotter.apply(anyString())).thenReturn(PNG);
        var fixture = helper.createFullSeasonFixture("Test_RcGraphic");
        leg = fixture.race();
        fixture.match().getRaces().add(leg);
        ref = RacecastReference.match(fixture.match().getId()).value();
        lineups.save(new RaceLineup(leg, helper.createDriver("Test_RcGraphic_H1", "H1"), fixture.homeTeam()));
        lineups.save(new RaceLineup(leg, helper.createDriver("Test_RcGraphic_A1", "A1"), fixture.awayTeam()));
        for (var team : List.of(fixture.homeTeam(), fixture.awayTeam())) {
            var card = Path.of(uploadDir, "team-cards", fixture.season().getId().toString(),
                    team.getShortName().replaceAll("[^a-zA-Z0-9._-]", "_") + ".png");
            Files.createDirectories(card.getParent());
            Files.write(card, PNG);
            created.add(card);
        }
        entityManager.flush();
        entityManager.clear();
        leg = races.findById(leg.getId()).orElseThrow();
    }

    @AfterEach
    void removeFiles() throws IOException {
        for (var path : created) Files.deleteIfExists(path);
    }

    @Test
    void givenFullyMatchedDraft_whenRendering_thenStatusCarriesTheGraphicOfThatRevision() {
        // given
        results.receive(body(row(1, "h1", "Test_RcGraphic_H1"), row(2, "a1", "Test_RcGraphic_A1")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();

        // when
        graphics.render(draft.getId(), draft.getRevision());

        // then
        assertThat(results.status(ref, leg.getId().toString()).orElseThrow().graphicUrl())
                .isEqualTo("/racecast/v1/graphic/" + draft.getId() + "/1.png");
        assertThat(graphics.graphic(draft.getId(), 1)).as("the PNG is kept for racecast to fetch").isPresent();
        graphics.graphic(draft.getId(), 1).ifPresent(created::add);
    }

    @Test
    void givenDraftWithUnmatchedName_whenRendering_thenNoGraphic() {
        // given
        results.receive(body(row(1, "h1", "Test_RcGraphic_H1"), row(2, "x", "Nobody Known")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();

        // when
        graphics.render(draft.getId(), draft.getRevision());

        // then
        assertThat(results.status(ref, leg.getId().toString()).orElseThrow().graphicUrl())
                .as("an incomplete classification never goes on air").isNull();
        assertThat(graphics.graphic(draft.getId(), 1)).isEmpty();
    }

    @Test
    void givenResendDuringRender_whenAskingStatus_thenNoGraphicOfTheOldRevision() {
        // given
        results.receive(body(row(1, "h1", "Test_RcGraphic_H1"), row(2, "a1", "Test_RcGraphic_A1")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();
        graphics.render(draft.getId(), 1);
        graphics.graphic(draft.getId(), 1).ifPresent(created::add);

        // when
        results.receive(body(row(1, "a1", "Test_RcGraphic_A1"), row(2, "h1", "Test_RcGraphic_H1")));

        // then
        assertThat(results.status(ref, leg.getId().toString()).orElseThrow().graphicUrl())
                .as("revision 2 has no graphic until it is rendered").isNull();
        graphics.render(draft.getId(), 2);
        graphics.graphic(draft.getId(), 2).ifPresent(created::add);
        assertThat(results.status(ref, leg.getId().toString()).orElseThrow().graphicUrl()).endsWith("/2.png");
        assertThat(graphics.graphic(draft.getId(), 1)).as("an older revision's file is removed").isEmpty();
    }

    @Test
    void givenDraftRows_whenBuildingTheGraphic_thenTeamTotalsEqualTheLiveScore() {
        // given
        var liveAnswer = live.live(new LiveState(1, ref, leg.getId().toString(), "race",
                List.of(new LiveState.Row(1, "a1", "Test_RcGraphic_A1", null, null), new LiveState.Row(2, "h1", "Test_RcGraphic_H1", null, null)), null));
        var liveScore = liveAnswer.widgets().get(RacecastLiveService.LIVE_SCORE).values();
        results.receive(body(row(1, "a1", "Test_RcGraphic_A1"), row(2, "h1", "Test_RcGraphic_H1")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();

        // when
        graphics.render(draft.getId(), draft.getRevision());
        graphics.graphic(draft.getId(), draft.getRevision()).ifPresent(created::add);

        // then
        var html = ArgumentCaptor.forClass(String.class);
        verify(screenshotter).apply(html.capture());
        var totals = OVERALL.matcher(html.getValue()).results().map(match -> match.group(1)).toList();
        assertThat(totals).as("home and away totals of the graphic equal the live widget")
                .containsExactly(liveScore.get(0).value(), liveScore.get(1).value());
    }

    private ResultBody body(ResultBody.Row... rows) {
        return new ResultBody(1, ref, leg.getId().toString(), null, null, null, List.of(rows));
    }

    private static ResultBody.Row row(int pos, String entry, String driver) {
        return new ResultBody.Row(pos, entry, driver, null, true, "finished");
    }
}
