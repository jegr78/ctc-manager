package org.ctc.trailer;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class FfmpegGraphBuilderTest {

    private static final Path DIR = Path.of("/work");

    @Test
    void givenRaceVisualLayers_whenSceneArgs_thenBackgroundZoomsAndOverlaysSlideIn() {
        // given
        var layers = List.of(layer("race-visual", "background"), layer("race-visual", "car"), layer("race-visual", "foreground"));

        // when
        var args = FfmpegGraphBuilder.sceneArgs(layers, DIR.resolve("scene-02.mp4"));

        // then
        String graph = args.get(args.indexOf("-filter_complex") + 1);
        assertThat(graph).contains("zoompan=z='1+0.06*on/180'", "d=180", "s=1920x1080");
        assertThat(graph).as("car enters from the right").contains("overlay=x='max(0,80-80*t/0.4)'");
        assertThat(graph).as("foreground enters from the left").contains("overlay=x='min(0,-80+80*t/0.4)'");
        assertThat(args).containsSubsequence("-t", "6.000").endsWith("/work/scene-02.mp4");
        assertThat(args.stream().filter(arg -> arg.endsWith(".png"))).hasSize(3).allMatch(arg -> arg.startsWith("/"));
    }

    @Test
    void givenFirstScene_whenSegmentArgs_thenItKeepsItsStartAndFadesIntoTheNext() {
        // when
        var args = FfmpegGraphBuilder.segmentArgs(DIR.resolve("a.mp4"), DIR.resolve("b.mp4"), Duration.ofSeconds(4), true, DIR.resolve("s.mp4"));

        // then
        assertThat(graph(args)).contains("trim=start_frame=0,", "xfade=transition=fade:duration=0.500:offset=3.500");
        assertThat(args).containsSubsequence("-i", "/work/a.mp4", "-t", "0.500", "-i", "/work/b.mp4")
                .containsSubsequence("-c:v", "libx264", "-crf", "20", "-pix_fmt", "yuv420p").endsWith("/work/s.mp4");
    }

    @Test
    void givenMiddleAndLastScene_whenSegmentArgs_thenTheFadeThatOpenedThemIsCutOff() {
        // when
        var middle = FfmpegGraphBuilder.segmentArgs(DIR.resolve("b.mp4"), DIR.resolve("c.mp4"), Duration.ofSeconds(8), false, DIR.resolve("s.mp4"));
        var last = FfmpegGraphBuilder.segmentArgs(DIR.resolve("c.mp4"), null, Duration.ofSeconds(6), false, DIR.resolve("s.mp4"));

        // then
        assertThat(graph(middle)).contains("trim=start_frame=15,", "offset=7.000");
        assertThat(graph(last)).contains("trim=start_frame=15,").doesNotContain("xfade");
        assertThat(last.stream().filter("-i"::equals)).as("the last scene opens one clip").hasSize(1);
    }

    @Test
    void givenScenes_whenTotalLength_thenEveryCrossFadeOverlaps() {
        assertThat(FfmpegGraphBuilder.totalLength(List.of(Duration.ofSeconds(4), Duration.ofSeconds(8)))).isEqualTo(Duration.ofMillis(11_500));
    }

    @Test
    void givenSegments_whenFinalArgs_thenVideoIsCopiedAndMusicLoopedCutAndFadedOut() {
        // when
        var args = FfmpegGraphBuilder.finalArgs(DIR.resolve("segments.txt"), Duration.ofMillis(11_500), DIR.resolve("m.mp3"), DIR.resolve("out.mp4"));

        // then
        assertThat(FfmpegGraphBuilder.segmentList(List.of(DIR.resolve("segment-00.mp4"), DIR.resolve("segment-01.mp4"))))
                .isEqualTo("file 'segment-00.mp4'\nfile 'segment-01.mp4'\n");
        assertThat(args).as("atrim cuts long music, so looping is always safe")
                .containsSubsequence("-f", "concat", "-i", "/work/segments.txt", "-stream_loop", "-1", "-i", "/work/m.mp3")
                .containsSubsequence("-c:v", "copy", "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart");
        assertThat(graph(args)).contains("atrim=0:11.500", "afade=t=out:st=9.500:d=2.000");
    }

    @Test
    void givenVideoShorterThanFadeOut_whenFinalArgs_thenFadeCoversHalfTheVideoFromZero() {
        // when
        var args = FfmpegGraphBuilder.finalArgs(DIR.resolve("segments.txt"), Duration.ofMillis(1_500), DIR.resolve("m.mp3"), DIR.resolve("out.mp4"));

        // then
        assertThat(graph(args)).contains("afade=t=out:st=0.750:d=0.750");
    }

    private static String graph(List<String> args) {
        return args.get(args.indexOf("-filter_complex") + 1);
    }

    private static TrailerLayer layer(String scene, String name) {
        return new TrailerLayer(scene, 2, name, DIR.resolve("02-" + scene + "-" + name + ".png"), Duration.ofSeconds(6));
    }
}
