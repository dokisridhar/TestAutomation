import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Robot;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * A low-resolution record of a run: half-size pictures of the Forms window in <run folder>/video, each named by the
 * milliseconds since the start. A picture is written only when the screen changed. The History page plays them.
 */
final class Video {
    static final long EVERY = 500; // milliseconds between looks at the screen
    static final int KEEP_RUNS = 20;
    static final long KEEP_BYTES = 200L << 20;

    static boolean on; // --video
    private static volatile Thread recorder;

    static void start(Path run) {
        if (!on) return;
        try {
            Path folder = Files.createDirectories(run.resolve("video"));
            Robot robot = new Robot(); // its own, so that it never waits for the one that types and clicks
            Thread t = new Thread(() -> record(robot, folder), "video");
            t.setDaemon(true);
            recorder = t;
            t.start();
        } catch (Exception e) {
            HybridAgent.ui.log("   no video: " + e.getMessage());
        }
    }

    /** Ends the recording, then drops the oldest videos over the limits. A run never fails for want of a video. */
    static void stop(Path run) {
        Thread t = recorder;
        if (t == null) return;
        recorder = null;
        try {
            t.interrupt();
            t.join(3_000);
            HybridAgent.ui.log("Video: %d pictures, %.1f MB".formatted(frames(run.resolve("video")).length, size(run.resolve("video")) / 1048576.0));
            int removed = prune(run.getParent(), KEEP_RUNS, KEEP_BYTES);
            if (removed > 0) HybridAgent.ui.log("   removed " + removed + " older video(s) to save space; their logs and screenshots stay");
        } catch (Exception e) {
            HybridAgent.ui.log("   video: " + e.getMessage());
        }
    }

    private static void record(Robot robot, Path folder) {
        long begun = System.currentTimeMillis();
        byte[] last = null;
        try {
            while (recorder == Thread.currentThread()) {
                byte[] now = jpeg(half(robot.createScreenCapture(new Rectangle(VisionAgent.win))));
                if (!Arrays.equals(now, last)) Files.write(folder.resolve("%09d.jpg".formatted(System.currentTimeMillis() - begun)), now);
                last = now;
                Thread.sleep(EVERY);
            }
        } catch (InterruptedException e) {
            // the run is over
        } catch (Exception e) {
            System.out.println("video stopped: " + e.getMessage());
        }
    }

    static BufferedImage half(BufferedImage from) {
        BufferedImage to = new BufferedImage(Math.max(1, from.getWidth() / 2), Math.max(1, from.getHeight() / 2), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = to.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(from, 0, 0, to.getWidth(), to.getHeight(), null);
        g.dispose();
        return to;
    }

    static byte[] jpeg(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return out.toByteArray();
    }

    static File[] frames(Path folder) {
        File[] all = folder.toFile().listFiles((d, name) -> name.matches("\\d+\\.jpg"));
        if (all == null) return new File[0];
        Arrays.sort(all);
        return all;
    }

    static long size(Path folder) {
        return Arrays.stream(frames(folder)).mapToLong(File::length).sum();
    }

    /** Keeps the newest videos within both limits, and always the newest one. Only video pictures are deleted. */
    static int prune(Path runs, int keepRuns, long keepBytes) throws IOException {
        List<Path> videos = new ArrayList<>();
        try (var dirs = Files.newDirectoryStream(runs, "hybrid-*")) {
            for (Path d : dirs) if (frames(d.resolve("video")).length > 0) videos.add(d.resolve("video"));
        }
        videos.sort(Comparator.comparing((Path p) -> p.getParent().getFileName().toString()).reversed());
        long total = 0;
        int kept = 0, removed = 0;
        for (Path video : videos) {
            total += size(video);
            if (kept == 0 || kept < keepRuns && total <= keepBytes) {
                kept++;
                continue;
            }
            for (File frame : frames(video)) Files.delete(frame.toPath());
            video.toFile().delete(); // stays if something else was put in it
            removed++;
        }
        return removed;
    }
}
