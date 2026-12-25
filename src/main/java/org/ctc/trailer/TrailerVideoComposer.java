package org.ctc.trailer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.ctc.media.MediaTool;
import org.ctc.media.job.MediaJobContext;
import org.springframework.stereotype.Component;

/** Encodes one clip per scene, cross-fades each into the next and joins the results with the music into the MP4. */
@Component
@RequiredArgsConstructor
public class TrailerVideoComposer {

    private static final Duration SCENE_TIMEOUT = Duration.ofMinutes(3);
    private static final Duration FINAL_TIMEOUT = Duration.ofMinutes(10);

    private final MediaTool media;

    public Path compose(List<TrailerLayer> layers, Path music, Path out, Path workDir, MediaJobContext ctx)
            throws IOException {
        Files.createDirectories(workDir);
        Map<Integer, List<TrailerLayer>> scenes = new TreeMap<>();
        for (var layer : layers) scenes.computeIfAbsent(layer.sceneIndex(), index -> new ArrayList<>()).add(layer);
        var clips = new ArrayList<Path>();
        var lengths = new ArrayList<Duration>();
        int done = 0;
        int steps = scenes.size() * 2 + 1;
        for (var scene : scenes.values()) {
            ctx.checkNotAbandoned();
            ctx.progress(++done, steps, "Encoding scene " + done + " of " + scenes.size());
            Path clip = workDir.resolve("clip-%02d.mp4".formatted(scene.getFirst().sceneIndex()));
            media.run(FfmpegGraphBuilder.sceneArgs(scene, clip), SCENE_TIMEOUT);
            clips.add(clip);
            lengths.add(scene.getFirst().sceneLength());
        }
        var segments = new ArrayList<Path>();
        for (int i = 0; i < clips.size(); i++) {
            ctx.checkNotAbandoned();
            ctx.progress(++done, steps, "Joining scene " + (i + 1) + " of " + clips.size());
            Path segment = workDir.resolve("segment-%02d.mp4".formatted(i));
            Path next = i + 1 < clips.size() ? clips.get(i + 1) : null;
            media.run(FfmpegGraphBuilder.segmentArgs(clips.get(i), next, lengths.get(i), i == 0, segment), SCENE_TIMEOUT);
            segments.add(segment);
            Files.deleteIfExists(clips.get(i));
        }
        ctx.checkNotAbandoned();
        ctx.progress(steps, steps, "Adding the music");
        Path list = Files.writeString(workDir.resolve("segments.txt"), FfmpegGraphBuilder.segmentList(segments));
        media.run(FfmpegGraphBuilder.finalArgs(list, FfmpegGraphBuilder.totalLength(lengths), music, out), FINAL_TIMEOUT);
        return out;
    }
}
