package app.vibecity.bot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Listens to a song file with ffmpeg (free, installed on the server): its length and tags (ffprobe), its loudness,
 * dynamics, peaks and dead air (the EBU R128 and silence filters), and its Chromaprint fingerprint (ffmpeg's built-in
 * chromaprint output, so no other tool is needed). The parsing is separate from running the tools, for tests.
 */
public class Audio {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Audio.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * What ffmpeg heard. Any measurement it couldn't make is {@code null}.
     *
     * @param lufs        integrated loudness
     * @param lra         loudness range (how much the loudness moves: dynamics)
     * @param truePeak    the highest true peak in dBFS (above about -0.1 means it clips on playback)
     * @param silence     seconds of dead air (2+ seconds below -50 dB)
     * @param tags        the file's tags (artist, title, album, copyright, publisher...), keys lower case
     * @param fingerprint Chromaprint's raw fingerprint of the first two minutes (empty if it couldn't be made)
     */
    public record Analysis(Double duration, Double lufs, Double lra, Double truePeak, Double silence,
                           Map<String, String> tags, int[] fingerprint) {}

    private final String ffmpeg;
    private final String ffprobe;

    public Audio(String ffmpeg, String ffprobe) {
        this.ffmpeg = ffmpeg;
        this.ffprobe = ffprobe;
    }

    /** True if ffmpeg runs here (checked once at startup; without it the Judge gives 0 and fingerprints are skipped). */
    public boolean available() {
        try {
            return run(List.of(ffmpeg, "-hide_banner", "-version"), 15).exit == 0;
        } catch (IOException e) {
            return false;
        }
    }

    public Analysis analyze(Path file) {
        Double duration = null;
        Map<String, String> tags = Map.of();
        try {
            Result probe = run(List.of(ffprobe, "-v", "quiet", "-print_format", "json", "-show_format", "-show_streams",
                    file.toString()), 60);
            if (probe.exit == 0) {
                JsonNode j = JSON.readTree(probe.out);
                duration = parseDouble(j.path("format").path("duration").asText(null));
                tags = tags(j);
            }
        } catch (IOException e) {
            log.warn("ffprobe failed: {}", e.getMessage());
        }
        Double lufs = null, lra = null, peak = null, silence = null;
        try {
            Result loud = run(List.of(ffmpeg, "-hide_banner", "-nostats", "-i", file.toString(),
                    "-af", "ebur128=peak=true,silencedetect=n=-50dB:d=2", "-f", "null", "-"), 180, true);
            String text = new String(loud.out, StandardCharsets.UTF_8);
            Loudness l = parseLoudness(text);
            lufs = l.lufs; lra = l.lra; peak = l.truePeak;
            silence = parseSilence(text);
        } catch (IOException e) {
            log.warn("ffmpeg loudness failed: {}", e.getMessage());
        }
        int[] fp = new int[0];
        try {
            Result r = run(List.of(ffmpeg, "-hide_banner", "-v", "error", "-i", file.toString(), "-t", "120",
                    "-f", "chromaprint", "-fp_format", "raw", "-"), 120);
            if (r.exit == 0) fp = ints(r.out);
        } catch (IOException e) {
            log.warn("ffmpeg fingerprint failed: {}", e.getMessage());
        }
        return new Analysis(duration, lufs, lra, peak, silence, tags, fp);
    }

    // ---------- parsing (pure) ----------

    record Loudness(Double lufs, Double lra, Double truePeak) {}

    private static final Pattern SUMMARY_I = Pattern.compile("Integrated loudness:\\s*\\R\\s*I:\\s*(-?[\\d.]+|-inf) LUFS");
    private static final Pattern SUMMARY_LRA = Pattern.compile("Loudness range:\\s*\\R\\s*LRA:\\s*(-?[\\d.]+) LU");
    private static final Pattern SUMMARY_PEAK = Pattern.compile("True peak:\\s*\\R\\s*Peak:\\s*(-?[\\d.]+|-inf) dBFS");
    private static final Pattern SILENCE = Pattern.compile("silence_duration: ([\\d.]+)");

    /** The summary block ffmpeg's ebur128 filter prints at the end. */
    static Loudness parseLoudness(String ffmpegOutput) {
        return new Loudness(find(SUMMARY_I, ffmpegOutput), find(SUMMARY_LRA, ffmpegOutput), find(SUMMARY_PEAK, ffmpegOutput));
    }

    /**
     * Seconds of silence. A silence still going at the end has no duration line; it then counts from its start to
     * the end, which the caller doesn't know here, so it's left out (the length check catches long silent tails).
     */
    static double parseSilence(String ffmpegOutput) {
        double total = 0;
        Matcher m = SILENCE.matcher(ffmpegOutput);
        while (m.find()) total += Double.parseDouble(m.group(1));
        return total;
    }

    /** Format and stream tags merged, keys in lower case. */
    static Map<String, String> tags(JsonNode probe) {
        Map<String, String> out = new LinkedHashMap<>();
        List<JsonNode> sources = new ArrayList<>();
        sources.add(probe.path("format").path("tags"));
        for (JsonNode s : probe.path("streams")) sources.add(s.path("tags"));
        for (JsonNode t : sources) {
            t.fields().forEachRemaining(f -> out.putIfAbsent(f.getKey().toLowerCase(), f.getValue().asText()));
        }
        return out;
    }

    /** Chromaprint's raw output: little-endian 32-bit numbers. */
    static int[] ints(byte[] raw) {
        ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        int[] out = new int[raw.length / 4];
        for (int i = 0; i < out.length; i++) out[i] = b.getInt();
        return out;
    }

    static byte[] bytes(int[] fp) {
        ByteBuffer b = ByteBuffer.allocate(fp.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int v : fp) b.putInt(v);
        return b.array();
    }

    private static Double find(Pattern p, String s) {
        Matcher m = p.matcher(s);
        if (!m.find()) return null;
        return "-inf".equals(m.group(1)) ? Double.NEGATIVE_INFINITY : parseDouble(m.group(1));
    }

    private static Double parseDouble(String s) {
        if (s == null) return null;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------- running the tools ----------

    private record Result(int exit, byte[] out) {}

    private static Result run(List<String> cmd, int timeoutSeconds) throws IOException {
        return run(cmd, timeoutSeconds, false);
    }

    /** Runs a tool and reads its output (stdout, or stderr merged in when {@code mergeErr}). Killed after the timeout. */
    private static Result run(List<String> cmd, int timeoutSeconds, boolean mergeErr) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(mergeErr);
        if (!mergeErr) pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> copy(p.getInputStream(), out), "ffmpeg-out");
        reader.start();
        try {
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IOException(cmd.get(0) + " took longer than " + timeoutSeconds + "s");
            }
            reader.join(5000);
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
        synchronized (out) {
            return new Result(p.exitValue(), out.toByteArray());
        }
    }

    private static void copy(InputStream in, ByteArrayOutputStream out) {
        byte[] buf = new byte[8192];
        try (in) {
            int n;
            while ((n = in.read(buf)) > 0) {
                synchronized (out) {
                    out.write(buf, 0, n);
                }
            }
        } catch (IOException ignored) {
            // the process ended
        }
    }
}
