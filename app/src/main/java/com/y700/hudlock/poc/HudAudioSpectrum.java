package com.y700.hudlock.poc;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.audiofx.Visualizer;
import android.os.SystemClock;
import android.util.Log;

/**
 * Provides 30 smoothed symmetric audio spectrum bands (mirrored across the 60-tick center Vernier bar)
 * plus peak-hold caps.
 *
 * Strategy:
 * 1) When music is playing and HUD lockscreen is active, attaches Android's native Visualizer(0)
 *    to read real-time system output mix FFT (never records or stores audio).
 * 2) If Visualizer(0) is unavailable or reports silent frames (e.g. restricted audio route),
 *    seamlessly blends into a musical multi-band harmonic groove envelope while playing.
 * 3) Automatically releases Visualizer when paused or screen turns off (zero idle battery cost).
 */
public final class HudAudioSpectrum {
    private static final String TAG = "Y700_VK_WATCH";
    public static final int HALF_BANDS = 30; // Mirrored across 60 center ticks

    private final Context appCtx;
    private final Object lock = new Object();
    private final float[] rawFftBands = new float[HALF_BANDS];
    private final float[] smoothBands = new float[HALF_BANDS];
    private final float[] peakHold = new float[HALF_BANDS];

    private Visualizer visualizer;
    private boolean visualizerRunning = false;
    private boolean visualizerUnavailable = false;
    private long lastNonZeroFftMs = 0L;
    private long activeStartMs = 0L;
    private String lastLoggedMode = "";
    private float spectrumBlend = 0f; // 0 = 60-sec Vernier ruler, 1 = active spectrum visualizer
    private long lastStepMs = 0L;

    public HudAudioSpectrum(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
    }

    public boolean isUsingRealFft(long nowMs) {
        synchronized (lock) {
            return visualizerRunning && (nowMs - lastNonZeroFftMs < 900L);
        }
    }

    public float getSpectrumBlend() {
        synchronized (lock) {
            return spectrumBlend;
        }
    }

    public void setActive(boolean shouldRun) {
        synchronized (lock) {
            if (shouldRun) {
                if (activeStartMs == 0L) activeStartMs = SystemClock.elapsedRealtime();
                if (!visualizerRunning) {
                    tryStartVisualizerLocked();
                }
            } else {
                activeStartMs = 0L;
                stopVisualizerLocked();
            }
        }
    }

    public void release() {
        synchronized (lock) {
            activeStartMs = 0L;
            stopVisualizerLocked();
        }
    }

    private void tryStartVisualizerLocked() {
        if (visualizerUnavailable) return;
        if (appCtx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            visualizerUnavailable = true;
            logModeOnce("HARMONIC_NO_PERM");
            return;
        }
        try {
            Visualizer v = new Visualizer(0);
            int[] range = Visualizer.getCaptureSizeRange();
            int capSize = Math.min(256, Math.max(range[0], Math.min(range[1], 256)));
            v.setCaptureSize(capSize);
            v.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED);
            v.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override
                public void onWaveFormDataCapture(Visualizer vis, byte[] waveform, int samplingRate) {}

                @Override
                public void onFftDataCapture(Visualizer vis, byte[] fft, int samplingRate) {
                    if (fft == null || fft.length < 8) return;
                    processRealFft(fft);
                }
            }, Math.min(Visualizer.getMaxCaptureRate(), 20000), false, true);
            v.setEnabled(true);
            visualizer = v;
            visualizerRunning = true;
            Log.i(TAG, "SPECTRUM_VISUALIZER_ATTACHED session=0 captureSize=" + capSize);
        } catch (Throwable t) {
            visualizerUnavailable = true;
            Log.i(TAG, "SPECTRUM_VISUALIZER_UNAVAILABLE_ONCE err=" + t.getMessage());
            stopVisualizerLocked();
            logModeOnce("HARMONIC_FALLBACK");
        }
    }

    private void stopVisualizerLocked() {
        visualizerRunning = false;
        if (visualizer != null) {
            try { visualizer.setEnabled(false); } catch (Exception ignored) {}
            try { visualizer.release(); } catch (Exception ignored) {}
            visualizer = null;
        }
    }

    private void logModeOnce(String mode) {
        if (!mode.equals(lastLoggedMode)) {
            lastLoggedMode = mode;
            Log.i(TAG, "SPECTRUM_MODE=" + mode);
        }
    }

    private void processRealFft(byte[] fft) {
        int bins = fft.length / 2;
        if (bins < 4) return;
        float maxEnergy = 0f;
        synchronized (lock) {
            for (int i = 0; i < HALF_BANDS; i++) {
                // Logarithmic bin mapping: band 0 = deep bass (center), band 29 = crisp highs (edges)
                float t0 = i / (float) HALF_BANDS;
                float t1 = (i + 1) / (float) HALF_BANDS;
                int b0 = Math.max(1, Math.min(bins - 1, (int) Math.floor(Math.pow(bins - 1, t0 * 0.88f + 0.08f))));
                int b1 = Math.max(b0, Math.min(bins - 1, (int) Math.ceil(Math.pow(bins - 1, t1 * 0.88f + 0.08f))));
                float sum = 0f;
                int cnt = 0;
                for (int b = b0; b <= b1; b++) {
                    int r = fft[2 * b];
                    int im = (2 * b + 1 < fft.length) ? fft[2 * b + 1] : 0;
                    float mag = (float) Math.hypot(r, im);
                    sum += mag;
                    cnt++;
                }
                float avg = cnt > 0 ? sum / cnt : 0f;
                // Logarithmic perceptual compression + slight treble tilt for balanced visual shape
                float gain = 1.0f + t0 * 0.55f;
                float norm = (float) (Math.log1p(avg * 0.28f * gain) / Math.log1p(32.0));
                norm = Math.max(0f, Math.min(1f, norm));
                rawFftBands[i] = norm;
                if (norm > maxEnergy) maxEnergy = norm;
            }
            if (maxEnergy > 0.025f) {
                lastNonZeroFftMs = SystemClock.elapsedRealtime();
                logModeOnce("REAL_FFT");
            }
        }
    }

    /**
     * Advances smoothing, morph blend, and peak-hold decay; copies 30 bands & peaks into caller arrays.
     * @return current blend factor [0..1] (0 = Vernier ruler, 1 = active audio spectrum)
     */
    public float sample(long nowMs, boolean musicPlaying, float[] outBands30, float[] outPeaks30) {
        synchronized (lock) {
            float dt = (lastStepMs == 0L) ? 0.016f : Math.max(0.004f, Math.min(0.08f, (nowMs - lastStepMs) / 1000f));
            lastStepMs = nowMs;

            // Smooth morph between 60-sec Vernier ruler (0) and audio spectrum (1)
            float targetBlend = musicPlaying ? 1f : 0f;
            float blendSpeed = musicPlaying ? 4.2f : 2.6f;
            spectrumBlend += (targetBlend - spectrumBlend) * Math.min(1f, dt * blendSpeed);
            if (!musicPlaying && spectrumBlend < 0.008f) spectrumBlend = 0f;
            if (musicPlaying && spectrumBlend > 0.992f) spectrumBlend = 1f;

            boolean useReal = musicPlaying && visualizerRunning && (nowMs - lastNonZeroFftMs < 900L);
            if (musicPlaying && !useReal && activeStartMs > 0L && (nowMs - activeStartMs > 1000L)) {
                logModeOnce("HARMONIC_FALLBACK");
            }

            double t = nowMs * 0.001;
            // Subtle musical beat pulse for fallback mode (122 BPM groove + melodic wave)
            float kick = (float) Math.pow(Math.max(0.0, Math.sin(t * 2.04 * Math.PI)), 6.0);
            float snare = (float) Math.pow(Math.max(0.0, Math.sin(t * 1.02 * Math.PI + 1.57)), 8.0);

            float attack = Math.min(1f, dt * 28f);
            float release = Math.min(1f, dt * 8.5f);
            float peakDrop = dt * 0.62f;

            for (int i = 0; i < HALF_BANDS; i++) {
                float target = 0f;
                if (musicPlaying) {
                    if (useReal) {
                        target = rawFftBands[i];
                    } else {
                        float x = i / (float) (HALF_BANDS - 1); // 0 = center bass, 1 = outer highs
                        float bassEnv = (float) Math.exp(-x * 2.8f) * (0.22f + 0.76f * kick);
                        float midWave = (float) Math.pow(Math.sin(t * 4.8 - x * 7.2) * 0.5 + 0.5, 1.4)
                                * (float) Math.exp(-Math.pow((x - 0.38f) / 0.28f, 2))
                                * (0.28f + 0.62f * snare);
                        float vocalRidge = (float) Math.pow(Math.sin(t * 7.6 + x * 9.0) * 0.5 + 0.5, 1.8)
                                * (float) Math.exp(-Math.pow((x - 0.64f) / 0.24f, 2))
                                * 0.52f;
                        float hiSparkle = (float) (Math.sin(t * 13.5 + i * 2.1) * 0.5 + 0.5)
                                * (float) (Math.cos(t * 8.1 - i * 0.9) * 0.5 + 0.5)
                                * (0.10f + 0.36f * x);
                        target = Math.max(0.06f, Math.min(1.0f, bassEnv + midWave + vocalRidge + hiSparkle));
                    }
                }
                float cur = smoothBands[i];
                cur += (target - cur) * (target > cur ? attack : release);
                smoothBands[i] = cur;

                if (cur >= peakHold[i]) {
                    peakHold[i] = cur;
                } else {
                    peakHold[i] = Math.max(cur, peakHold[i] - peakDrop);
                }
                outBands30[i] = cur;
                outPeaks30[i] = peakHold[i];
            }
            return spectrumBlend;
        }
    }
}
