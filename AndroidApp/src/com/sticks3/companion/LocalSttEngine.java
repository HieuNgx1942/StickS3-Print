package com.sticks3.companion;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;

/**
 * 100% On-Device Offline Vietnamese Speech-to-Text engine powered by
 * Sherpa-ONNX v2.0.4 + Zipformer-vi-30M-int8 (2026-02-09).
 * Loads model files straight from assets/stt_vi/ (zero duplicate storage copy!).
 * Requires zero Google account, zero API key, and handles unlimited audio duration.
 */
public class LocalSttEngine {
    public interface Callback {
        void onResult(String text);
        void onError(String reason);
    }

    private static final Object LOCK = new Object();
    private static OfflineRecognizer sRecognizer = null;
    private static String sInitError = null;
    private static boolean sWarming = false;

    public static boolean isReady() {
        synchronized (LOCK) {
            return sRecognizer != null;
        }
    }

    public static void warmUpAsync(Context ctx) {
        final Context appCtx = ctx.getApplicationContext();
        synchronized (LOCK) {
            if (sRecognizer != null || sWarming) return;
            sWarming = true;
        }
        new Thread(() -> {
            try {
                ensureInit(appCtx, false);
            } catch (Throwable ignored) {
            } finally {
                synchronized (LOCK) {
                    sWarming = false;
                }
            }
        }, "StickS3-STT-Warmup").start();
    }

    private static OfflineRecognizer ensureInit(Context ctx, boolean allowRetry) {
        synchronized (LOCK) {
            if (sRecognizer != null) return sRecognizer;
            if (sInitError != null && !allowRetry) {
                throw new IllegalStateException(sInitError);
            }
            sInitError = null;
            try {
                int threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));

                FeatureConfig feat = new FeatureConfig();
                feat.setSampleRate(16000);
                feat.setFeatureDim(80);

                OfflineTransducerModelConfig transducer = new OfflineTransducerModelConfig();
                transducer.setEncoder("stt_vi/encoder.onnx");
                transducer.setDecoder("stt_vi/decoder.onnx");
                transducer.setJoiner("stt_vi/joiner.onnx");

                OfflineModelConfig model = new OfflineModelConfig();
                model.setTransducer(transducer);
                model.setTokens("stt_vi/tokens.txt");
                model.setNumThreads(threads);
                model.setProvider("cpu");
                model.setModelType("transducer");
                model.setDebug(false);

                OfflineRecognizerConfig cfg = new OfflineRecognizerConfig();
                cfg.setFeatConfig(feat);
                cfg.setModelConfig(model);
                cfg.setDecodingMethod("greedy_search");

                sRecognizer = new OfflineRecognizer(ctx.getAssets(), cfg);
                return sRecognizer;
            } catch (Throwable t) {
                sInitError = (t.getMessage() != null && !t.getMessage().isEmpty())
                    ? t.getMessage()
                    : t.getClass().getSimpleName();
                throw new IllegalStateException(sInitError, t);
            }
        }
    }

    public static void transcribe(Context ctx, short[] pcm, int sampleRate, Callback cb) {
        final Context appCtx = ctx.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        if (pcm == null || pcm.length < 1600) {
            main.post(() -> cb.onError("Âm thanh quá ngắn"));
            return;
        }
        new Thread(() -> {
            OfflineStream stream = null;
            try {
                OfflineRecognizer rec = ensureInit(appCtx, true);
                float[] samples = new float[pcm.length];
                int peak = 0;
                for (int i = 0; i < pcm.length; i++) {
                    int a = Math.abs((int) pcm[i]);
                    if (a > peak) peak = a;
                }
                // Gentle peak normalization toward ~0.75 full-scale (max 8x) for quiet speech
                float normGain = 1.0f;
                if (peak > 80 && peak < 24000) {
                    normGain = Math.min(8.0f, 24576.0f / (float) peak);
                }
                for (int i = 0; i < pcm.length; i++) {
                    float v = (pcm[i] / 32768.0f) * normGain;
                    if (v > 1.0f) v = 1.0f;
                    else if (v < -1.0f) v = -1.0f;
                    samples[i] = v;
                }
                int sr = sampleRate > 0 ? sampleRate : 16000;
                synchronized (LOCK) {
                    stream = rec.createStream();
                    stream.acceptWaveform(samples, sr);
                    rec.decode(stream);
                    OfflineRecognizerResult res = rec.getResult(stream);
                    String text = (res != null && res.getText() != null) ? res.getText().trim() : "";
                    stream.release();
                    stream = null;

                    if (text.isEmpty()) {
                        main.post(() -> cb.onError("Không nghe rõ tiếng nói"));
                    } else {
                        String finalText = text;
                        main.post(() -> cb.onResult(finalText));
                    }
                }
            } catch (Throwable t) {
                if (stream != null) {
                    try { stream.release(); } catch (Throwable ignored) {}
                }
                String msg = (t.getMessage() != null && !t.getMessage().isEmpty())
                    ? t.getMessage()
                    : t.getClass().getSimpleName();
                main.post(() -> cb.onError(msg));
            }
        }, "StickS3-LocalSTT").start();
    }
}
