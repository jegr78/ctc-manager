package org.ctc.admin.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.ScoringService;
import org.ctc.sitegen.MatchdaysPageGenerator;
import org.ctc.sitegen.SiteGeneratorService;
import org.ctc.sitegen.SiteSlugger;
import org.ctc.sitegen.model.GenerationContext;
import org.ctc.sitegen.model.SiteSlugs;
import org.ctc.testsupport.RacePenaltyFixture;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.thymeleaf.TemplateEngine;
import static org.assertj.core.api.Assertions.*;

@CtcDevSpringBootContext
@Tag("integration")
class LineupPsnIdPresentationIT extends RacePenaltyFixture {
    @Autowired RaceRepository raceRows;
    @Autowired ScoringService scoring;
    @Autowired TemplateEngine engine;
    @Autowired MatchdaysPageGenerator pages;
    @Autowired SiteSlugger slugger;
    @TempDir Path output;

    @Test
    void givenPsnIdChosenForTheMatch_whenGeneratingMatchdayPageAndGraphics_thenTheyShowIt() {
        // given
        tx.executeWithoutResult(status -> {
            var race = raceRows.findById(raceId).orElseThrow();
            var row = lineups.findByRaceIdAndDriverId(raceId, homeDriver)
                    .orElseGet(() -> new RaceLineup(race, race.getResults().stream().map(RaceResult::getDriver)
                            .filter(driver -> driver.getId().equals(homeDriver)).findFirst().orElseThrow(), race.getHomeTeam()));
            row.setPsnId("Test_Former_Id");
            lineups.save(row);
        });

        // when / then
        tx.executeWithoutResult(status -> {
            try {
                var race = raceRows.findById(raceId).orElseThrow();
                var season = race.getMatchday().getSeason();
                var slugs = new SiteSlugs(Map.of(homeId, "test-home", awayId, "test-away"),
                        Map.of(homeDriver, "test-home-driver", awayDriver, "test-away-driver"), List.of());
                pages.generateDetails(new GenerationContext(output, season, "test", "Test", false, null, slugs), new SiteGeneratorService.GenerationResult());
                var page = Files.readString(output.resolve("season").resolve(slugger.slugify(season.getDisplayLabel()))
                        .resolve("matchday").resolve(slugger.matchdayFile(race.getMatchday())));
                assertThat(Jsoup.parse(page).select(".result-driver-name").eachText()).as("matchday page").contains("Test_Former_Id");

                var results = new ResultsGraphicService(engine, org.mockito.Mockito.mock(org.ctc.domain.service.StandingsService.class), scoring, lineups, org.ctc.testsupport.TestTeamCards.stub(), output.toString());
                assertThat(results.buildResultRows(race).getFirst().homeDriver()).as("results graphic").isEqualTo("Test_Former_Id");

                var directory = output.resolve("team-cards").resolve(seasonId.toString());
                Files.createDirectories(directory);
                for (var team : List.of(race.getHomeTeam(), race.getAwayTeam()))
                    Files.write(directory.resolve(team.getShortName().replaceAll("[^a-zA-Z0-9._-]", "_") + ".png"), new byte[]{1});
                var provisional = new ProvisionalScoresGraphicService(engine, org.mockito.Mockito.mock(org.ctc.domain.service.StandingsService.class), scoring, lineups, org.ctc.testsupport.TestTeamCards.stub(), output.toString(), null);
                assertThat(engine.process("admin/provisional-scores-render", provisional.buildContext(race, 1, race.getHomeTeam(), race.getAwayTeam())))
                        .as("provisional scores graphic").contains("Test_Former_Id");
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        });
    }
}
