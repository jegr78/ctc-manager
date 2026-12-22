package org.ctc.trailer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.MusicTrack;
import org.ctc.domain.service.CarCutoutService;
import org.ctc.domain.service.FileStorageService;
import org.ctc.domain.service.MusicLibraryService;
import org.ctc.media.cutout.CutoutModel;
import org.ctc.media.job.MediaJob;
import org.ctc.media.job.MediaJobContext;
import org.ctc.media.job.MediaJobExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class TrailerServiceTest {

    @Test
    void givenStorageWithoutResolvableTrailerFolder_whenRemoveInterruptedWork_thenStartupContinues() {
        // given
        var service = new TrailerService(mock(TrailerPlanService.class), mock(TrailerSceneRenderer.class), mock(TrailerVideoComposer.class),
                mock(CarCutoutService.class), mock(CutoutModel.class), mock(MusicLibraryService.class), mock(MediaJobExecutor.class),
                mock(FileStorageService.class), Clock.systemUTC());

        // when / then
        assertThatCode(service::removeInterruptedWork).as("startup cleanup never fails the application start").doesNotThrowAnyException();
    }

    @Test
    void givenCrashBetweenSwapMoves_whenRemoveInterruptedWork_thenPreviousTrailerMovedBack(@TempDir Path uploads) throws Exception {
        // given
        var files = mock(FileStorageService.class);
        when(files.resolve(anyString())).thenAnswer(call -> uploads.resolve(call.<String>getArgument(0).substring("/uploads/".length())));
        String id = UUID.randomUUID().toString();
        Path parent = Files.createDirectories(uploads.resolve("trailers/matchday"));
        Path old = Files.createDirectories(parent.resolve(".old-" + id + "-" + UUID.randomUUID()));
        Files.writeString(old.resolve("trailer.mp4"), "previous");
        Path staged = Files.createDirectories(parent.resolve(".new-" + UUID.randomUUID()));
        var service = service(files);

        // when
        service.removeInterruptedWork();

        // then
        assertThat(parent.resolve(id).resolve("trailer.mp4")).hasContent("previous");
        assertThat(old).doesNotExist();
        assertThat(staged).doesNotExist();
    }

    @Test
    void givenOldDirectoryNextToCurrentTrailer_whenRemoveInterruptedWork_thenOldDeletedAndCurrentKept(@TempDir Path uploads)
            throws Exception {
        // given
        var files = mock(FileStorageService.class);
        when(files.resolve(anyString())).thenAnswer(call -> uploads.resolve(call.<String>getArgument(0).substring("/uploads/".length())));
        String id = UUID.randomUUID().toString();
        Path parent = Files.createDirectories(uploads.resolve("trailers/round"));
        Files.writeString(Files.createDirectories(parent.resolve(id)).resolve("trailer.mp4"), "current");
        Path old = Files.createDirectories(parent.resolve(".old-" + id + "-" + UUID.randomUUID()));

        // when
        service(files).removeInterruptedWork();

        // then
        assertThat(parent.resolve(id).resolve("trailer.mp4")).hasContent("current");
        assertThat(old).doesNotExist();
    }

    @Test
    void givenMatchdayDeletedDuringTheRender_whenTheJobEnds_thenNoTrailerIsStored(@TempDir Path uploads) throws Exception {
        // given
        var scope = new TrailerScope.MatchdayScope(UUID.randomUUID());
        var files = mock(FileStorageService.class);
        when(files.resolve(anyString())).thenAnswer(call -> uploads.resolve(call.<String>getArgument(0).substring("/uploads/".length())));
        var plans = mock(TrailerPlanService.class);
        when(plans.plan(scope)).thenReturn(new TrailerPlan(scope, "Test MD1", "Test-Season 2026", null, List.of(), List.of(), Set.of()));
        var song = new MusicTrack();
        song.setTitle("Test song");
        song.setArtist("Test artist");
        var music = mock(MusicLibraryService.class);
        when(music.pick(any(), any())).thenReturn(Optional.of(song));
        when(music.resolveFile(song)).thenReturn(Files.writeString(uploads.resolve("song.mp3"), "music"));
        var composer = mock(TrailerVideoComposer.class);
        when(composer.compose(any(), any(), any(), any(), any()))
                .thenAnswer(call -> Files.writeString(call.getArgument(2), "video"));
        var jobs = mock(MediaJobExecutor.class);
        var service = new TrailerService(plans, mock(TrailerSceneRenderer.class), composer, mock(CarCutoutService.class),
                mock(CutoutModel.class), music, jobs, files, Clock.systemUTC());
        service.start(scope, null);
        var job = ArgumentCaptor.forClass(MediaJob.class);
        verify(jobs).submit(any(), any(), job.capture());
        var folder = uploads.resolve("trailers/matchday");
        when(plans.checklist(scope)).thenAnswer(call -> {
            assertThat(folder.resolve(scope.matchdayId().toString())).as("a deletion after the check finds the stored trailer").exists();
            throw new EntityNotFoundException("Matchday", scope.matchdayId());
        });

        // when / then
        assertThatThrownBy(() -> job.getValue().run(mock(MediaJobContext.class))).isInstanceOf(EntityNotFoundException.class);
        assertThat(folder).as("nothing would delete a trailer stored after its matchday").isEmptyDirectory();

        // given
        doReturn(null).when(plans).checklist(scope);

        // when
        job.getValue().run(mock(MediaJobContext.class));

        // then
        assertThat(service.latest(scope)).as("the trailer of an existing matchday").isPresent();
    }

    private static TrailerService service(FileStorageService files) {
        return new TrailerService(mock(TrailerPlanService.class), mock(TrailerSceneRenderer.class), mock(TrailerVideoComposer.class),
                mock(CarCutoutService.class), mock(CutoutModel.class), mock(MusicLibraryService.class), mock(MediaJobExecutor.class),
                files, Clock.systemUTC());
    }
}
