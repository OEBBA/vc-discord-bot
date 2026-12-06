package app.vibecity.bot;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

/** The VibeCity Judge, ffmpeg's output parsing, fingerprints and the "someone else's song" checks. */
class JudgeAndRightsTest {

    static final String FFMPEG_TAIL = """
            [Parsed_silencedetect_1 @ 0] silence_start: 10.2
            [Parsed_silencedetect_1 @ 0] silence_end: 13.4 | silence_duration: 3.2
            [Parsed_silencedetect_1 @ 0] silence_end: 99.0 | silence_duration: 2.5
            [Parsed_ebur128_0 @ 0] Summary:

              Integrated loudness:
                I:         -13.8 LUFS
                Threshold: -24.0 LUFS

              Loudness range:
                LRA:         6.1 LU
                Threshold: -34.0 LUFS

              True peak:
                Peak:       -0.6 dBFS
            """;

    @Test
    void readsLoudnessPeaksAndSilenceFromFfmpeg() {
        Audio.Loudness l = Audio.parseLoudness(FFMPEG_TAIL);
        assertThat(l.lufs()).isEqualTo(-13.8);
        assertThat(l.lra()).isEqualTo(6.1);
        assertThat(l.truePeak()).isEqualTo(-0.6);
        assertThat(Audio.parseSilence(FFMPEG_TAIL)).isEqualTo(5.7, org.assertj.core.data.Offset.offset(0.001));
    }

    @Test
    void fingerprintBytesRoundTrip() {
        int[] fp = {1, -2, 0x7fffffff, 123456};
        assertThat(Audio.ints(Audio.bytes(fp))).containsExactly(fp);
    }

    static Audio.Analysis analysis(Double len, Double lufs, Double lra, Double peak, Double silence) {
        return new Audio.Analysis(len, lufs, lra, peak, silence, Map.of(), new int[0]);
    }

    @Test
    void aWellMadeSongGetsTheFull10() {
        Judge.Verdict v = Judge.score(analysis(200.0, -12.0, 6.0, -1.0, 0.0));
        assertThat(v.points()).isEqualTo(10);
        assertThat(v.notes()).hasSize(5).allSatisfy(n -> assertThat(n).startsWith("✅"));
    }

    @Test
    void quietClippedSquashedAndShortCostsPoints() {
        Judge.Verdict v = Judge.score(analysis(40.0, -25.0, 0.5, 1.2, 10.0));
        assertThat(v.points()).isZero();
        assertThat(String.join("\n", v.notes())).contains("quiet").contains("clipping").contains("squashed").contains("trim the silence");
    }

    @Test
    void inBetweenGetsPartPoints() {
        // loudness 2 (a bit quiet), peaks 1, dynamics 1, air 1, length 1
        assertThat(Judge.score(analysis(400.0, -18.0, 14.0, 0.3, 0.0)).points()).isEqualTo(6);
    }

    @Test
    void sameFileSamePoints() {
        var a = analysis(180.0, -9.5, 4.0, -0.2, 3.0);
        assertThat(Judge.score(a).points()).isEqualTo(Judge.score(a).points());
    }

    @Test
    void theSameRecordingIsRecognisedEvenShiftedAndSlightlyDifferent() {
        Random r = new Random(7);
        int[] song = new int[900];
        for (int i = 0; i < song.length; i++) song[i] = r.nextInt();
        int[] reencoded = new int[880];
        for (int i = 0; i < reencoded.length; i++) reencoded[i] = song[i + 12] ^ (r.nextInt(10) == 0 ? 1 << r.nextInt(32) : 0);
        int[] other = new int[900];
        for (int i = 0; i < other.length; i++) other[i] = r.nextInt();

        assertThat(Judge.similarity(song, reencoded)).isGreaterThan(Judge.SAME_RECORDING);
        assertThat(Judge.similarity(song, other)).isLessThan(0.6);
        assertThat(Judge.similarity(song, new int[10])).isZero();   // too short to compare
    }

    // ---------- rights ----------

    Rights rights = new Rights(List.of("Drake", "Taylor Swift", "A$AP Rocky", "Def Jam"));

    @Test
    void famousNamesInTheTitleOrTagsAreStopped() {
        assertThat(rights.problem("Hotline Bling - Drake", Map.of())).contains("drake");
        assertThat(rights.problem("my song", Map.of("artist", "Taylor Swift"))).contains("taylor swift");
        assertThat(rights.problem("Praise the Lord", Map.of("album_artist", "A$AP ROCKY"))).contains("asap rocky");
        assertThat(rights.problem("x", Map.of("copyright", "℗ 2021 Def Jam Recordings"))).contains("def jam");
    }

    @Test
    void ownSongsPassEvenWithSimilarLetters() {
        assertThat(rights.problem("Drakeford Nights", Map.of("artist", "Nova"))).isNull();
        assertThat(rights.problem("Swiftly", Map.of())).isNull();
        assertThat(rights.problem("Late Night Drive", Map.of("encoder", "Lavf60 Drake"))).isNull();   // tool tags are ignored
    }

    @Test
    void downloadSiteMarksAreStopped() {
        assertThat(rights.problem("Song (Official Audio)", Map.of())).contains("official audio");
        assertThat(rights.problem("song", Map.of("comment", "downloaded from y2mate"))).contains("y2mate");
        assertThat(rights.problem("song", Map.of("purl", "https://www.youtube.com/watch?v=x"))).contains("video site");
    }

    @Test
    void theListFileIsOptional() {
        assertThat(Rights.load(java.nio.file.Path.of("does-not-exist.txt")).size()).isZero();
        assertThat(Rights.load(java.nio.file.Path.of("content", "blocked-artists.txt")).size()).isGreaterThan(100);
    }
}
