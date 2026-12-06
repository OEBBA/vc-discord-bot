package app.vibecity.bot;

import java.util.ArrayList;
import java.util.List;

/**
 * The VibeCity Judge: up to 10 points for how well a song is made, from what ffmpeg measured (no AI, nothing paid,
 * and the same file always gets the same points). In a battle these points are added to the crowd's votes, one point
 * per vote, into one score.
 * <ul>
 *   <li>Loudness, up to 3: streaming-ready is about -16 to -7 LUFS.</li>
 *   <li>Clean peaks, up to 2: true peak at or under -0.1 dBFS (no clipping on playback).</li>
 *   <li>Dynamics, up to 2: a loudness range of 3 to 12 LU (it breathes, but isn't all over the place).</li>
 *   <li>No dead air, 1: 5% silence or less.</li>
 *   <li>Length, up to 2: 1:30 to 5:30 is a full song.</li>
 * </ul>
 */
public final class Judge {

    private Judge() {}

    public static final int MAX = 10;

    /** The points and a short line per check, for the artist's private feedback. */
    public record Verdict(int points, List<String> notes) {}

    public static Verdict score(Audio.Analysis a) {
        if (a == null) return new Verdict(0, List.of("The Judge couldn't listen to this file."));
        List<String> notes = new ArrayList<>();
        int pts = 0;

        Double i = a.lufs();
        int loud;
        if (i == null || i.isInfinite()) loud = 0;
        else if (i >= -16 && i <= -7) loud = 3;
        else if (i >= -19 && i <= -5) loud = 2;
        else if (i >= -22 && i <= -3) loud = 1;
        else loud = 0;
        pts += loud;
        notes.add(mark(loud, 3) + " Loudness " + (i == null || i.isInfinite() ? "not measured" : fmt(i) + " LUFS")
                + (loud == 3 ? "" : i != null && i < -16 ? " (quiet: aim for about -14)" : " (very loud: aim for about -14)"));

        Double tp = a.truePeak();
        int peaks;
        if (tp == null) peaks = 0;
        else if (tp <= -0.1) peaks = 2;
        else if (tp <= 0.5) peaks = 1;
        else peaks = 0;
        pts += peaks;
        notes.add(mark(peaks, 2) + " Peaks " + (tp == null ? "not measured" : fmt(tp) + " dBFS")
                + (peaks == 2 ? "" : " (clipping: leave a little headroom)"));

        Double lra = a.lra();
        int dyn;
        if (lra == null) dyn = 0;
        else if (lra >= 3 && lra <= 12) dyn = 2;
        else if (lra >= 1.5 && lra <= 16) dyn = 1;
        else dyn = 0;
        pts += dyn;
        notes.add(mark(dyn, 2) + " Dynamics " + (lra == null ? "not measured" : fmt(lra) + " LU")
                + (dyn == 2 ? "" : lra != null && lra < 3 ? " (squashed flat)" : " (swings a lot)"));

        Double len = a.duration();
        double silence = a.silence() == null ? 0 : a.silence();
        int air = len != null && len > 0 && silence / len <= 0.05 ? 1 : 0;
        pts += air;
        notes.add(mark(air, 1) + " Dead air " + (len == null ? "not measured" : Math.round(silence) + "s")
                + (air == 1 ? "" : " (trim the silence)"));

        int length;
        if (len == null) length = 0;
        else if (len >= 90 && len <= 330) length = 2;
        else if (len >= 45 && len <= 480) length = 1;
        else length = 0;
        pts += length;
        notes.add(mark(length, 2) + " Length " + (len == null ? "not measured" : minutes(len))
                + (length == 2 ? "" : " (a full song is 1:30 to 5:30)"));

        return new Verdict(pts, notes);
    }

    // ---------- same recording? ----------

    /** Two fingerprints this alike (share of matching bits at the best alignment) are the same recording. */
    public static final double SAME_RECORDING = 0.80;

    /**
     * How alike two Chromaprint fingerprints are, 0.5 (unrelated) to 1.0 (identical), at the best alignment within
     * about ±6 seconds (one number is ~0.12 s). Needs about 10 seconds in common; less is 0.
     */
    public static double similarity(int[] a, int[] b) {
        if (a == null || b == null) return 0;
        int minOverlap = 80;
        double best = 0;
        for (int offset = -50; offset <= 50; offset++) {
            int start = Math.max(0, -offset);
            int end = Math.min(a.length, b.length - offset);
            int n = end - start;
            if (n < minOverlap) continue;
            long diff = 0;
            for (int k = start; k < end; k++) diff += Integer.bitCount(a[k] ^ b[k + offset]);
            double sim = 1.0 - diff / (32.0 * n);
            if (sim > best) best = sim;
        }
        return best;
    }

    private static String mark(int got, int max) {
        return got == max ? "✅" : got == 0 ? "❌" : "➖";
    }

    private static String fmt(double d) {
        return String.format(java.util.Locale.US, "%.1f", d);
    }

    static String minutes(double seconds) {
        long s = Math.round(seconds);
        return s / 60 + ":" + String.format("%02d", s % 60);
    }
}
