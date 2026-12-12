package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.ctc.domain.model.InfoGraphic;
import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.model.Season;
import org.ctc.domain.service.InfoGraphicDeletedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InfoGraphicImageServiceTest {
    @TempDir Path uploads;
    private InfoGraphicGraphicService renderer;
    private InfoGraphicImageService service;
    private InfoGraphic graphic;

    @BeforeEach
    void setUp() throws Exception {
        renderer = mock(InfoGraphicGraphicService.class);
        when(renderer.loadTemplate()).thenReturn("<html></html>");
        when(renderer.render(anyInt(), any())).thenReturn(new byte[]{1, 2, 3});
        service = new InfoGraphicImageService(renderer, uploads.toString());
        var season = new Season();
        season.setYear(2027);
        graphic = new InfoGraphic();
        graphic.setId(UUID.randomUUID());
        graphic.setSeason(season);
        graphic.apply(InfoGraphicContent.of("Quick", "Facts", "Game On!", "One"));
    }

    @Test
    void givenUnchangedGraphic_whenRequestedTwice_thenRenderedOnce() throws Exception {
        // when
        var first = service.png(graphic);
        var second = service.png(graphic);

        // then
        assertThat(second).isEqualTo(first);
        assertThat(Files.readAllBytes(first)).containsExactly(1, 2, 3);
        verify(renderer, times(1)).render(anyInt(), any());
    }

    @Test
    void givenEditedGraphic_whenRequested_thenRenderedAgainAndTheOldFileRemoved() throws Exception {
        // given
        var old = service.png(graphic);
        graphic.apply(InfoGraphicContent.of("Quick", "Facts", "Game On!", "Two"));

        // when
        var current = service.png(graphic);

        // then
        assertThat(current).isNotEqualTo(old);
        assertThat(old).doesNotExist();
        verify(renderer, times(2)).render(anyInt(), any());
    }

    @Test
    void givenChangedTemplate_whenRequested_thenTheHashChanges() {
        // given
        var content = graphic.content();

        // when / then
        assertThat(InfoGraphicImageService.hash(2027, content, "a")).isNotEqualTo(InfoGraphicImageService.hash(2027, content, "b"));
        assertThat(InfoGraphicImageService.hash(2027, content, "a")).isNotEqualTo(InfoGraphicImageService.hash(2028, content, "a"));
    }

    @Test
    void givenDeletedGraphic_whenTheEventArrives_thenItsFilesAreRemoved() throws Exception {
        // given
        var file = service.png(graphic);

        // when
        service.onDeleted(new InfoGraphicDeletedEvent(graphic.getId()));

        // then
        assertThat(file.getParent()).doesNotExist();
    }
}
