package com.sticks3.companion;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hands-free Vietnamese Speech-to-Text for PCM audio streamed from StickS3 over BLE.
 * Uses Android 13+ (API 33) RecognizerIntent.EXTRA_AUDIO_SOURCE with a ParcelFileDescriptor pipe.
 * Automatically reports onFallbackNeeded() on older Android or OEM recognizers that reject piped audio.
 */
public class AudioTranscriber {

    public interface Callback {
        void onResult(String text);
        void onFallbackNeeded(String reason);
    }

    public static void transcribePcm(Context ctx, short[] pcm, int sampleRate, long silenceMs, Callback cb) {
        if (pcm == null || pcm.length < 1600) {
            cb.onFallbackNeeded("Âm thanh quá ngắn");
            return;
        }
        if (Build.VERSION.SDK_INT < 33) {
            cb.onFallbackNeeded("Android < 13");
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            cb.onFallbackNeeded("Chưa có SpeechRecognizer");
            return;
        }

        final Handler main = new Handler(Looper.getMainLooper());
        final AtomicBoolean done = new AtomicBoolean(false);
        final int sr = sampleRate > 0 ? sampleRate : 16000;

        main.post(() -> {
            ParcelFileDescriptor[] pipe;
            try {
                pipe = ParcelFileDescriptor.createPipe();
            } catch (Exception e) {
                if (done.compareAndSet(false, true)) {
                    cb.onFallbackNeeded("Lỗi tạo pipe: " + e.getMessage());
                }
                return;
            }

            final ParcelFileDescriptor readFd = pipe[0];
            final ParcelFileDescriptor writeFd = pipe[1];
            final SpeechRecognizer recognizer = SpeechRecognizer.createSpeechRecognizer(ctx);

            final Runnable cleanup = () -> {
                try { readFd.close(); } catch (Exception ignored) {}
                try { writeFd.close(); } catch (Exception ignored) {}
                try { recognizer.destroy(); } catch (Exception ignored) {}
            };

            final Runnable timeoutTask = () -> {
                if (done.compareAndSet(false, true)) {
                    cleanup.run();
                    cb.onFallbackNeeded("STT quá thời gian");
                }
            };

            long timeoutMs = Math.max(10000L, (pcm.length * 1000L / sr) + 6000L);
            main.postDelayed(timeoutTask, timeoutMs);

            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle partialResults) {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onError(int error) {
                    if (done.compareAndSet(false, true)) {
                        main.removeCallbacks(timeoutTask);
                        cleanup.run();
                        cb.onFallbackNeeded("STT lỗi mã " + error);
                    }
                }

                @Override
                public void onResults(Bundle results) {
                    if (!done.compareAndSet(false, true)) return;
                    main.removeCallbacks(timeoutTask);
                    ArrayList<String> list = results != null
                        ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        : null;
                    cleanup.run();
                    if (list != null && !list.isEmpty()) {
                        String text = list.get(0).trim();
                        if (!text.isEmpty()) {
                            cb.onResult(text);
                            return;
                        }
                    }
                    cb.onFallbackNeeded("Không nhận ra giọng nói");
                }
            });

            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN");
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readFd);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, sr);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs > 0 ? silenceMs : 2800L);

            try {
                recognizer.startListening(intent);
            } catch (Exception e) {
                if (done.compareAndSet(false, true)) {
                    main.removeCallbacks(timeoutTask);
                    cleanup.run();
                    cb.onFallbackNeeded("STT không nhận audio nguồn: " + e.getMessage());
                }
                return;
            }

            // Stream PCM in 3200-byte (100ms) chunks at ~3x real-time
            new Thread(() -> {
                try (OutputStream os = new ParcelFileDescriptor.AutoCloseOutputStream(writeFd)) {
                    int samplesPerChunk = 1600; // 100ms @ 16kHz
                    byte[] buf = new byte[samplesPerChunk * 2];
                    int idx = 0;
                    while (idx < pcm.length && !done.get()) {
                        int n = Math.min(samplesPerChunk, pcm.length - idx);
                        for (int i = 0; i < n; i++) {
                            short s = pcm[idx + i];
                            buf[i * 2] = (byte) (s & 0xFF);
                            buf[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
                        }
                        os.write(buf, 0, n * 2);
                        os.flush();
                        idx += n;
                        Thread.sleep(35);
                    }
                    // Trailing 600ms silence to trigger end-of-speech cleanly
                    byte[] silence = new byte[samplesPerChunk * 2];
                    for (int s = 0; s < 6 && !done.get(); s++) {
                        os.write(silence);
                        os.flush();
                        Thread.sleep(35);
                    }
                } catch (Exception ignored) {
                }
            }, "StickS3-STT-Pipe").start();
        });
    }
}
