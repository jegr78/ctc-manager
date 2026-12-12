package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.InfoGraphic;
import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.InfoGraphicRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class InfoGraphicServiceIT {
    @Autowired InfoGraphicService service;
    @Autowired InfoGraphicRepository repository;
    @Autowired SeasonRepository seasons;
    @Autowired SeasonManagementService seasonManagement;

    private Season season;

    @BeforeEach
    void setUp() {
        season = season("Test-Info Season 2099", 2099, 1);
    }

    @Test
    void givenNewGraphics_whenCreating_thenAppendedInOrderWithSlugsFromTheTitle() {
        // when
        var first = service.create(season.getId(), content("Quick", "Facts"), true);
        var second = service.create(season.getId(), content("Quick", "Facts"), false);

        // then
        assertThat(service.list(season.getId())).extracting(InfoGraphic::getId).containsExactly(first.getId(), second.getId());
        assertThat(first.getSlug()).isEqualTo("quick-facts");
        assertThat(second.getSlug()).as("a duplicate title gets a numbered slug").isEqualTo("quick-facts-2");
        assertThat(first.isShowInStream()).isTrue();
    }

    @Test
    void givenExistingGraphic_whenRenaming_thenSlugStaysStable() {
        // given
        var graphic = service.create(season.getId(), content("Quick", "Facts"), false);

        // when
        var updated = service.update(graphic.getId(), content("Season", "Facts"), true);

        // then
        assertThat(updated.getSlug()).isEqualTo("quick-facts");
        assertThat(updated.title()).isEqualTo("Season Facts");
        assertThat(updated.isShowInStream()).isTrue();
    }

    @Test
    void givenTextThatDoesNotFit_whenCreating_thenRejectedAndNothingStored() {
        // given
        var tooMuch = InfoGraphicContent.of("Too", "Much", null, String.join("\n", Collections.nCopies(14, "x ".repeat(140).strip())));

        // when / then
        assertThatThrownBy(() -> service.create(season.getId(), tooMuch, false)).isInstanceOf(ValidationException.class);
        assertThat(repository.existsBySeasonId(season.getId())).isFalse();
    }

    @Test
    void givenThreeGraphics_whenMovingTheLastUp_thenItSwapsWithItsPredecessor() {
        // given
        var a = service.create(season.getId(), content("A", null), false);
        var b = service.create(season.getId(), content("B", null), false);
        var c = service.create(season.getId(), content("C", null), false);

        // when
        service.move(c.getId(), true);
        service.move(a.getId(), true);

        // then
        assertThat(service.list(season.getId())).extracting(InfoGraphic::getId)
                .as("moving the first graphic up changes nothing").containsExactly(a.getId(), c.getId(), b.getId());
    }

    @Test
    void givenEmptySeason_whenCreatingDefaults_thenTheSetIsStoredWithItsStreamFlags() {
        // when
        service.createDefaults(season.getId(), InfoGraphicDefaults.CTC_2027);

        // then
        assertThat(service.list(season.getId())).extracting(InfoGraphic::getSlug, InfoGraphic::isShowInStream)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("quick-facts", true),
                        org.assertj.core.groups.Tuple.tuple("lobby-host", false),
                        org.assertj.core.groups.Tuple.tuple("race-director", false));
    }

    @Test
    void givenSourceSeasonWithGraphics_whenCopying_thenTargetGetsEqualTextsAfterItsOwnGraphics() {
        // given
        var source = season("Test-Info Source 2098", 2098, 1);
        service.createDefaults(source.getId(), InfoGraphicDefaults.CTC_2026);
        service.create(season.getId(), content("Own", null), false);

        // when
        service.copyFrom(season.getId(), source.getId());

        // then
        var copied = service.list(season.getId());
        assertThat(copied).extracting(InfoGraphic::title).containsExactly("Own", "Quick Facts", "Lobby Host", "Race Director");
        assertThat(copied.get(1).getBullets()).isEqualTo(InfoGraphicDefaults.CTC_2026.graphics().getFirst().content().bulletText());
        assertThat(service.list(source.getId())).hasSize(3);
    }

    @Test
    void givenSameSeason_whenCopying_thenRejected() {
        // when / then
        assertThatThrownBy(() -> service.copyFrom(season.getId(), season.getId())).isInstanceOf(ValidationException.class);
    }

    @Test
    void givenGraphic_whenDeleting_thenRemaining() {
        // given
        var graphic = service.create(season.getId(), content("A", null), false);

        // when
        service.delete(graphic.getId());

        // then
        assertThat(repository.existsBySeasonId(season.getId())).isFalse();
    }

    @Test
    void givenSeasonWithGraphics_whenDeletingTheSeason_thenItsGraphicsAreRemoved() {
        // given
        service.create(season.getId(), content("A", null), false);
        repository.flush();

        // when
        seasonManagement.delete(season.getId());
        seasons.flush();

        // then
        assertThat(repository.existsBySeasonId(season.getId())).isFalse();
    }

    private Season season(String name, int year, int number) {
        var value = new Season();
        value.setName(name);
        value.setYear(year);
        value.setNumber(number);
        return seasons.saveAndFlush(value);
    }

    private static InfoGraphicContent content(String line1, String line2) {
        return InfoGraphicContent.of(line1, line2, "Cheat Sheet", "First\nSecond");
    }
}
