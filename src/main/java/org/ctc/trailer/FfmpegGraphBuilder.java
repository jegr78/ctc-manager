package org.ctc.trailer;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** Builds the ffmpeg argument lists for one scene clip and for the final trailer; pure functions without I/O. */
public final class FfmpegGraphBuilder {

    static final int FPS = 30;
    static final double CROSSFADE = 0.5;
    private static final int CROSSFADE_FRAMES = (int) (CROSSFADE * FPS);
    private static final double SLIDE = 0.4;
    private static final double FADE_OUT = 2.0;

    private FfmpegGraphBuilder() {
    }

    /** One scene: a slow zoom on the background, the car sliding in from the right and the foreground from the left. */
    public static List<String> sceneArgs(List<TrailerLayer> layers, Path out) {
        double seconds = layers.getFirst().sceneLength().toMillis() / 1000.0;
        int frames = (int) Math.round(seconds * FPS);
        var args = new ArrayList<String>();
        var graph = new StringBuilder();
        String current = null;
        for (int i = 0; i < layers.size(); i++) {
            var layer = layers.get(i);
            if ("background".equals(layer.name())) {
                args.addAll(List.of("-i", layer.png().toAbsolutePath().toString()));
                graph.append("[").append(i).append(":v]scale=3840:-2,zoompan=z='1+0.06*on/").append(frames)
                        .append("':x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':d=").append(frames)
                        .append(":s=1920x1080:fps=").append(FPS).append(",format=rgba[l").append(i).append("];");
            } else {
                args.addAll(List.of("-loop", "1", "-framerate", String.valueOf(FPS), "-t", seconds(seconds), "-i",
                        layer.png().toAbsolutePath().toString()));
                String x = "car".equals(layer.name()) ? "max(0,80-80*t/" + SLIDE + ")" : "min(0,-80+80*t/" + SLIDE + ")";
                graph.append("[").append(i).append(":v]format=rgba,fade=t=in:st=0:d=").append(SLIDE).append(":alpha=1[o").append(i).append("];")
                        .append("[").append(current).append("][o").append(i).append("]overlay=x='").append(x).append("':y=0[l").append(i).append("];");
            }
            current = "l" + i;
        }
        graph.append("[").append(current).append("]format=yuv420p[v]");
        args.addAll(List.of("-filter_complex", graph.toString(), "-map", "[v]", "-t", seconds(seconds), "-r", String.valueOf(FPS),
                "-c:v", "libx264", "-preset", "medium", "-crf", "18", "-pix_fmt", "yuv420p", "-an", "-y", out.toAbsolutePath().toString()));
        return List.copyOf(args);
    }

    /**
     * One clip from the end of the fade that opened it up to and including the fade into the next clip, which is null
     * for the last one. Only two clips are open at a time, because ffmpeg's memory grows with every open clip.
     */
    public static List<String> segmentArgs(Path clip, Path next, Duration length, boolean first, Path out) {
        int start = first ? 0 : CROSSFADE_FRAMES;
        var args = new ArrayList<>(List.of("-i", clip.toAbsolutePath().toString()));
        String cut = "[0:v]trim=start_frame=" + start + ",setpts=PTS-STARTPTS";
        String graph = cut + "[v]";
        if (next != null) {
            args.addAll(List.of("-t", seconds(CROSSFADE), "-i", next.toAbsolutePath().toString()));
            double offset = (Math.round(length.toMillis() * FPS / 1000.0) - start - CROSSFADE_FRAMES) / (double) FPS;
            graph = cut + "[a];[a][1:v]xfade=transition=fade:duration=" + seconds(CROSSFADE) + ":offset=" + seconds(offset) + "[v]";
        }
        args.addAll(List.of("-filter_complex", graph, "-map", "[v]", "-r", String.valueOf(FPS), "-c:v", "libx264", "-preset", "medium",
                "-crf", "20", "-pix_fmt", "yuv420p", "-an", "-y", out.toAbsolutePath().toString()));
        return List.copyOf(args);
    }

    /** The content of the file that names the segments next to it for {@link #finalArgs}. */
    public static String segmentList(List<Path> segments) {
        return segments.stream().map(segment -> "file '" + segment.getFileName() + "'\n").collect(Collectors.joining());
    }

    /** The listed segments in a row without another encoding, with the music looped, cut to the video and faded out. */
    public static List<String> finalArgs(Path segmentList, Duration total, Path music, Path out) {
        double totalSeconds = total.toMillis() / 1000.0;
        double fade = Math.min(FADE_OUT, totalSeconds / 2);
        String graph = "[1:a]atrim=0:" + seconds(totalSeconds) + ",asetpts=PTS-STARTPTS,afade=t=out:st="
                + seconds(totalSeconds - fade) + ":d=" + seconds(fade) + "[a]";
        return List.of("-f", "concat", "-i", segmentList.toAbsolutePath().toString(), "-stream_loop", "-1", "-i",
                music.toAbsolutePath().toString(), "-filter_complex", graph, "-map", "0:v", "-map", "[a]", "-t", seconds(totalSeconds),
                "-c:v", "copy", "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", "-y", out.toAbsolutePath().toString());
    }

    public static Duration totalLength(List<Duration> lengths) {
        long millis = lengths.stream().mapToLong(Duration::toMillis).sum() - Math.round(CROSSFADE * 1000) * Math.max(0, lengths.size() - 1);
        return Duration.ofMillis(millis);
    }

    private static String seconds(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }
}
