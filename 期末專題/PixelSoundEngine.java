import javax.sound.sampled.*;

// ==================== 8-BIT 萬聖節雙曲目音樂與最後 10 秒倒數音效引擎 ====================
public class PixelSoundEngine {
    public enum BgmTrack { LOBBY, INGAME }

    private static volatile boolean bgmRunning = false;
    private static volatile BgmTrack currentTrack = BgmTrack.LOBBY;
    private static volatile boolean trackChanged = false;
    private static volatile int currentBgmVolume = 80;
    private static volatile int currentSfxVolume = 100;
    private static final float SAMPLE_RATE = 44100f;

    private static final int[][] LOBBY_MELODY = {
        {62, 210}, {69, 210}, {65, 210}, {69, 210},
        {64, 210}, {70, 210}, {67, 210}, {70, 210},
        {62, 210}, {69, 210}, {65, 210}, {68, 210},
        {69, 420}, {0, 210},  {61, 210},
        {62, 210}, {65, 210}, {69, 210}, {74, 210},
        {73, 210}, {70, 210}, {69, 210}, {67, 210},
        {65, 210}, {64, 210}, {62, 420},
        {62, 210}, {64, 210}, {65, 210}, {67, 210},
        {69, 315}, {72, 105}, {77, 210}, {76, 210},
        {74, 315}, {72, 105}, {69, 420},
        {70, 210}, {74, 210}, {79, 210}, {77, 210},
        {76, 420}, {72, 210}, {0, 210},
        {74, 210}, {76, 210}, {77, 210}, {81, 210},
        {79, 210}, {77, 210}, {76, 210}, {74, 210},
        {72, 315}, {69, 105}, {70, 210}, {72, 210},
        {69, 630}, {0, 210}
    };

    private static final int[][] INGAME_MELODY = {
        {62, 165}, {0, 75},   {65, 165}, {69, 165}, {72, 200}, {69, 165}, {65, 165}, {64, 200},
        {62, 165}, {0, 75},   {65, 165}, {69, 165}, {74, 200}, {72, 165}, {69, 165}, {65, 200},
        {67, 165}, {0, 75},   {70, 165}, {74, 165}, {72, 200}, {70, 165}, {69, 165}, {67, 200},
        {64, 165}, {69, 165}, {73, 165}, {76, 200}, {74, 300}, {0, 100},  {69, 200}, {0, 140},
        {65, 165}, {69, 165}, {72, 165}, {77, 200}, {76, 165}, {74, 165}, {72, 165}, {69, 200},
        {67, 165}, {70, 165}, {74, 165}, {79, 200}, {77, 165}, {76, 165}, {74, 165}, {70, 200},
        {69, 165}, {72, 165}, {74, 165}, {76, 200}, {74, 165}, {70, 165}, {69, 165}, {65, 200},
        {64, 165}, {67, 165}, {69, 165}, {73, 200}, {74, 340}, {0, 140}
    };

    public static void setBgmVolume(int vol) {
        currentBgmVolume = Math.max(0, Math.min(100, vol));
    }

    public static void setSfxVolume(int vol) {
        currentSfxVolume = Math.max(0, Math.min(100, vol));
    }

    public static void switchBgmTrack(BgmTrack track) {
        if (currentTrack != track) {
            currentTrack = track;
            trackChanged = true;
        }
    }

    public static void startHalloweenBgm() {
        if (bgmRunning) return;
        bgmRunning = true;
        Thread bgmThread = new Thread(() -> {
            AudioFormat format = new AudioFormat(SAMPLE_RATE, 8, 1, true, false);
            try (SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
                line.open(format);
                line.start();
                int idx = 0;
                while (bgmRunning) {
                    if (trackChanged) {
                        trackChanged = false;
                        idx = 0;
                        line.flush();
                    }
                    boolean isIngame = (currentTrack == BgmTrack.INGAME);
                    int[][] melody = isIngame ? INGAME_MELODY : LOBBY_MELODY;
                    int[] note = melody[idx % melody.length];
                    writeMelodicWave(line, note[0], note[1],
                        currentBgmVolume * (isIngame ? 0.17 : 0.22), isIngame);
                    idx++;
                }
            } catch (Exception ignored) {}
        }, "Halloween-BGM-Thread");
        bgmThread.setDaemon(true);
        bgmThread.start();
    }

    public static void playClickSfx() {
        playToneAsync(new int[][]{{76, 40}, {83, 55}}, currentSfxVolume * 0.32);
    }

    public static void playSuccessSfx() {
        playToneAsync(new int[][]{{67, 50}, {72, 50}, {79, 85}}, currentSfxVolume * 0.38);
    }

    public static void playBoomSfx() {
        playToneAsync(new int[][]{{45, 70}, {38, 90}, {31, 130}}, currentSfxVolume * 0.45);
    }

    public static void playItemSfx() {
        playToneAsync(new int[][]{{72, 45}, {76, 45}, {81, 45}, {88, 90}}, currentSfxVolume * 0.38);
    }

    public static void playCountdownTickSfx(int secLeft) {
        if (currentSfxVolume <= 0) return;
        if (secLeft <= 3) {
            playToneAsync(new int[][]{{88, 45}, {93, 45}}, currentSfxVolume * 0.42);
        } else {
            int tickNote = (secLeft % 2 == 0) ? 84 : 79;
            playToneAsync(new int[][]{{tickNote, 55}}, currentSfxVolume * 0.36);
        }
    }

    private static void playToneAsync(int[][] notes, double maxAmp) {
        Thread t = new Thread(() -> {
            if (maxAmp <= 0) return;
            AudioFormat format = new AudioFormat(SAMPLE_RATE, 8, 1, true, false);
            try (SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
                line.open(format);
                line.start();
                for (int[] n : notes) {
                    writeMelodicWave(line, n[0], n[1], maxAmp, false);
                }
                line.drain();
            } catch (Exception ignored) {}
        });
        t.setDaemon(true);
        t.start();
    }

    private static void writeMelodicWave(SourceDataLine line, int midiNote, int durationMs, double amplitude, boolean pizzicato) {
        int totalSamples = (int) ((durationMs / 1000.0) * SAMPLE_RATE);
        byte[] buffer = new byte[totalSamples];
        if (midiNote > 0 && amplitude > 0) {
            double freq = 440.0 * Math.pow(2.0, (midiNote - 69) / 12.0);
            double period = SAMPLE_RATE / freq;
            for (int i = 0; i < totalSamples; i++) {
                double progress = (double) i / totalSamples;
                double envelope;
                double wave;
                if (pizzicato) {
                    envelope = Math.exp(-progress * 3.8) * Math.min(1.0, i / 180.0);
                    double phase = (2.0 * Math.PI * i) / period;
                    wave = Math.sin(phase) * 0.72 + Math.sin(phase * 2.0) * 0.28;
                } else {
                    envelope = (i > totalSamples * 0.82) ? (totalSamples - i) / (totalSamples * 0.18) : 1.0;
                    wave = ((i % period) < (period / 2.0)) ? 1.0 : -1.0;
                }
                buffer[i] = (byte) (wave * amplitude * envelope);
            }
        }
        line.write(buffer, 0, buffer.length);
    }
}