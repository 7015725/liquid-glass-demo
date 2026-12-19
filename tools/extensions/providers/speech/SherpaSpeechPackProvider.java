package com.flowglass.ext.speech;

import com.flowglass.demo.system.ext.SpeechEngineProvider;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizerResult;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig;
import java.io.File;

/**
 * Self-contained sherpa-onnx (16 KB arm64-v8a static-linked ORT) offline Chinese speech provider.
 * Loaded dynamically from `pack.speech.sherpa-arm64-v8a.fgpack` via read-only DexClassLoader.
 *
 * <p>The sherpa-onnx bindings are Kotlin-compiled while the host APK is R8-obfuscated, so the pack
 * dex must bundle the minimal Kotlin runtime classes it references (see docs/extensions.md §3).
 */
public final class SherpaSpeechPackProvider implements SpeechEngineProvider {
    private OnlineRecognizer recognizer;

    @Override
    public synchronized boolean initialize(File modelDir) {
        try {
            release();
            if (modelDir == null || !modelDir.isDirectory()) return false;
            File modelFile = new File(modelDir, "model.int8.onnx");
            File tokensFile = new File(modelDir, "tokens.txt");
            if (!modelFile.isFile() || !tokensFile.isFile()) return false;

            OnlineModelConfig modelConfig = new OnlineModelConfig();
            modelConfig.setZipformer2Ctc(new OnlineZipformer2CtcModelConfig(modelFile.getAbsolutePath()));
            modelConfig.setTokens(tokensFile.getAbsolutePath());
            modelConfig.setNumThreads(2);
            modelConfig.setProvider("cpu");
            modelConfig.setDebug(false);

            FeatureConfig featConfig = new FeatureConfig();
            featConfig.setSampleRate(16000);
            featConfig.setFeatureDim(80);

            OnlineRecognizerConfig config = new OnlineRecognizerConfig();
            config.setFeatConfig(featConfig);
            config.setModelConfig(modelConfig);
            config.setDecodingMethod("greedy_search");
            config.setEnableEndpoint(false);

            // Passing null AssetManager loads directly from the extracted filesystem paths.
            recognizer = new OnlineRecognizer(null, config);
            return true;
        } catch (Throwable t) {
            android.util.Log.e("FlowGlass/SherpaASR", "initialize failed", t);
            release();
            return false;
        }
    }

    @Override
    public synchronized String transcribePcm16(short[] pcmSamples, int sampleRateHz) {
        if (recognizer == null || pcmSamples == null || pcmSamples.length == 0) {
            return "";
        }
        int rate = sampleRateHz > 0 ? sampleRateHz : 16000;
        float[] samples = new float[pcmSamples.length];
        for (int i = 0; i < pcmSamples.length; i++) {
            samples[i] = pcmSamples[i] / 32768.0f;
        }
        // Append 0.6s trailing silence so streaming Zipformer CTC flushes the final Chinese syllables.
        float[] tailPadding = new float[(int) (rate * 0.6f)];

        OnlineStream stream = recognizer.createStream("");
        try {
            stream.acceptWaveform(samples, rate);
            stream.acceptWaveform(tailPadding, rate);
            stream.inputFinished();
            while (recognizer.isReady(stream)) {
                recognizer.decode(stream);
            }
            OnlineRecognizerResult result = recognizer.getResult(stream);
            return result != null && result.getText() != null ? result.getText().trim() : "";
        } catch (Throwable t) {
            android.util.Log.e("FlowGlass/SherpaASR", "transcribePcm16 failed", t);
            return "";
        } finally {
            try { stream.release(); } catch (Throwable ignored) {}
        }
    }

    @Override
    public synchronized void release() {
        if (recognizer != null) {
            try { recognizer.release(); } catch (Throwable ignored) {}
            recognizer = null;
        }
    }
}
