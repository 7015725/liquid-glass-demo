package com.flowglass.ext.ocr;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import com.flowglass.demo.system.ext.OcrBlock;
import com.flowglass.demo.system.ext.OcrEngineProvider;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Self-contained ONNX Runtime (16 KB arm64-v8a) PP-OCRv3/v4 text detector & recognizer.
 * Loaded dynamically from `pack.ocr.rapid-arm64-v8a.fgpack` via read-only DexClassLoader.
 */
public final class RapidOcrPackProvider implements OcrEngineProvider {
    private static final int DET_MAX_SIDE = 960;
    private static final float DET_PIXEL_THRESH = 0.30f;
    private static final float DET_BOX_THRESH = 0.50f;
    private static final int REC_HEIGHT = 48;
    private static final int REC_MAX_WIDTH = 1280;
    private static final float REC_MIN_CONFIDENCE = 0.45f;
    private static final int MAX_BOXES = 120;

    private static final float[] DET_MEAN = {0.485f, 0.456f, 0.406f};
    private static final float[] DET_STD = {0.229f, 0.224f, 0.225f};

    private OrtEnvironment env;
    private OrtSession detSession;
    private OrtSession recSession;
    private String detInputName;
    private String recInputName;
    private List<String> vocab = Collections.emptyList();

    @Override
    public synchronized boolean initialize(File modelDir) {
        try {
            release();
            if (modelDir == null || !modelDir.isDirectory()) return false;
            File detFile = findFirstExisting(modelDir, "ch_PP-OCRv4_det_infer.onnx", "ch_PP-OCRv3_det_infer.onnx");
            File recFile = findFirstExisting(modelDir, "ch_PP-OCRv4_rec_infer.onnx", "ch_PP-OCRv3_rec_infer.onnx");
            File keysFile = new File(modelDir, "ppocr_keys_v1.txt");
            if (detFile == null || recFile == null || !keysFile.isFile()) return false;

            // Load libonnxruntime.so explicitly inside this DexClassLoader namespace before JNI init.
            File packRoot = modelDir.getParentFile();
            if (packRoot != null) {
                File libDir = new File(packRoot, "lib/arm64-v8a");
                if (libDir.isDirectory()) {
                    System.setProperty("onnxruntime.native.path", libDir.getAbsolutePath());
                }
            }
            try {
                System.loadLibrary("onnxruntime");
            } catch (UnsatisfiedLinkError ignored) {
                // Fall back to OnnxRuntime.init() resolution path.
            }

            vocab = loadVocab(keysFile);
            if (vocab.isEmpty()) return false;

            env = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            try {
                opts.setIntraOpNumThreads(2);
                detSession = env.createSession(detFile.getAbsolutePath(), opts);
                recSession = env.createSession(recFile.getAbsolutePath(), opts);
            } finally {
                opts.close();
            }
            detInputName = detSession.getInputNames().iterator().next();
            recInputName = recSession.getInputNames().iterator().next();
            return true;
        } catch (Throwable t) {
            android.util.Log.e("FlowGlass/RapidOCR", "initialize failed", t);
            release();
            return false;
        }
    }

    @Override
    public synchronized List<OcrBlock> recognizeRgba(byte[] rgba, int width, int height) {
        if (detSession == null || recSession == null || rgba == null || width <= 0 || height <= 0) {
            return Collections.emptyList();
        }
        if (rgba.length < width * height * 4) return Collections.emptyList();

        try {
            List<int[]> boxes = detectBoxes(rgba, width, height);
            if (boxes.isEmpty()) return Collections.emptyList();
            List<OcrBlock> out = new ArrayList<>(boxes.size());
            for (int[] box : boxes) {
                RecResult rec = recognizeBox(rgba, width, height, box[0], box[1], box[2], box[3]);
                if (rec != null && !rec.text.isEmpty() && rec.confidence >= REC_MIN_CONFIDENCE) {
                    out.add(new OcrBlock(rec.text, box[0], box[1], box[2], box[3], rec.confidence));
                }
            }
            return out;
        } catch (Throwable t) {
            android.util.Log.e("FlowGlass/RapidOCR", "recognizeRgba failed", t);
            return Collections.emptyList();
        }
    }

    @Override
    public synchronized void release() {
        if (detSession != null) {
            try { detSession.close(); } catch (Throwable ignored) {}
            detSession = null;
        }
        if (recSession != null) {
            try { recSession.close(); } catch (Throwable ignored) {}
            recSession = null;
        }
    }

    private List<int[]> detectBoxes(byte[] rgba, int srcW, int srcH) throws Exception {
        float scale = 1.0f;
        int maxSide = Math.max(srcW, srcH);
        if (maxSide > DET_MAX_SIDE) {
            scale = (float) DET_MAX_SIDE / (float) maxSide;
        }
        int detW = Math.max(32, Math.round(srcW * scale / 32.0f) * 32);
        int detH = Math.max(32, Math.round(srcH * scale / 32.0f) * 32);

        float[] input = new float[3 * detH * detW];
        int plane = detH * detW;
        float scaleX = (float) srcW / (float) detW;
        float scaleY = (float) srcH / (float) detH;

        for (int y = 0; y < detH; y++) {
            int sy = Math.min(srcH - 1, (int) (y * scaleY));
            int srcRow = sy * srcW * 4;
            int dstRow = y * detW;
            for (int x = 0; x < detW; x++) {
                int sx = Math.min(srcW - 1, (int) (x * scaleX));
                int off = srcRow + sx * 4;
                float r = (rgba[off] & 0xFF) / 255.0f;
                float g = (rgba[off + 1] & 0xFF) / 255.0f;
                float b = (rgba[off + 2] & 0xFF) / 255.0f;
                int idx = dstRow + x;
                // PaddleOCR DBNet expects BGR normalized with ImageNet mean/std.
                input[idx] = (b - DET_MEAN[0]) / DET_STD[0];
                input[plane + idx] = (g - DET_MEAN[1]) / DET_STD[1];
                input[2 * plane + idx] = (r - DET_MEAN[2]) / DET_STD[2];
            }
        }

        float[] probMap = new float[plane];
        long[] shape = new long[]{1L, 3L, detH, detW};
        OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape);
        try (OrtSession.Result res = detSession.run(Collections.singletonMap(detInputName, tensor))) {
            OnnxTensor outTensor = (OnnxTensor) res.get(0);
            FloatBuffer fb = outTensor.getFloatBuffer();
            fb.rewind();
            int copyLen = Math.min(probMap.length, fb.remaining());
            fb.get(probMap, 0, copyLen);
        } finally {
            tensor.close();
        }

        boolean[] visited = new boolean[plane];
        int[] queue = new int[plane];
        List<int[]> boxes = new ArrayList<>();

        for (int idx = 0; idx < plane; idx++) {
            if (visited[idx] || probMap[idx] < DET_PIXEL_THRESH) continue;
            int head = 0;
            int tail = 0;
            queue[tail++] = idx;
            visited[idx] = true;

            int minX = detW, minY = detH, maxX = 0, maxY = 0;
            float scoreSum = 0f;
            int count = 0;

            while (head < tail) {
                int cur = queue[head++];
                int cx = cur % detW;
                int cy = cur / detW;
                if (cx < minX) minX = cx;
                if (cx > maxX) maxX = cx;
                if (cy < minY) minY = cy;
                if (cy > maxY) maxY = cy;
                scoreSum += probMap[cur];
                count++;

                if (cx > 0) {
                    int n = cur - 1;
                    if (!visited[n] && probMap[n] >= DET_PIXEL_THRESH) { visited[n] = true; queue[tail++] = n; }
                }
                if (cx + 1 < detW) {
                    int n = cur + 1;
                    if (!visited[n] && probMap[n] >= DET_PIXEL_THRESH) { visited[n] = true; queue[tail++] = n; }
                }
                if (cy > 0) {
                    int n = cur - detW;
                    if (!visited[n] && probMap[n] >= DET_PIXEL_THRESH) { visited[n] = true; queue[tail++] = n; }
                }
                if (cy + 1 < detH) {
                    int n = cur + detW;
                    if (!visited[n] && probMap[n] >= DET_PIXEL_THRESH) { visited[n] = true; queue[tail++] = n; }
                }
            }

            int bw = maxX - minX + 1;
            int bh = maxY - minY + 1;
            if (bw < 3 || bh < 3 || count < 6) continue;
            float meanScore = scoreSum / count;
            if (meanScore < DET_BOX_THRESH) continue;

            // DBNet unclip expansion to restore shrunk text kernel to full glyph bounds.
            float pad = Math.min(bw, bh) * 0.45f;
            int padX = Math.max(2, Math.round(pad * 1.25f));
            int padY = Math.max(2, Math.round(pad * 0.85f));
            int x1 = Math.max(0, Math.round((minX - padX) * scaleX));
            int y1 = Math.max(0, Math.round((minY - padY) * scaleY));
            int x2 = Math.min(srcW - 1, Math.round((maxX + padX) * scaleX));
            int y2 = Math.min(srcH - 1, Math.round((maxY + padY) * scaleY));
            if (x2 - x1 >= 6 && y2 - y1 >= 6) {
                boxes.add(new int[]{x1, y1, x2, y2});
            }
        }

        Collections.sort(boxes, new Comparator<int[]>() {
            @Override
            public int compare(int[] a, int[] b) {
                int dy = a[1] - b[1];
                if (Math.abs(dy) > 16) return dy;
                return a[0] - b[0];
            }
        });
        if (boxes.size() > MAX_BOXES) {
            return boxes.subList(0, MAX_BOXES);
        }
        return boxes;
    }

    private RecResult recognizeBox(byte[] rgba, int srcW, int srcH, int x1, int y1, int x2, int y2) throws Exception {
        int cropW = x2 - x1 + 1;
        int cropH = y2 - y1 + 1;
        if (cropW <= 2 || cropH <= 2) return null;

        int recW = Math.min(REC_MAX_WIDTH, Math.max(16, Math.round((float) cropW * REC_HEIGHT / (float) cropH)));
        float[] input = new float[3 * REC_HEIGHT * recW];
        int plane = REC_HEIGHT * recW;
        float sxStep = (float) cropW / (float) recW;
        float syStep = (float) cropH / (float) REC_HEIGHT;

        for (int y = 0; y < REC_HEIGHT; y++) {
            int sy = Math.min(srcH - 1, y1 + (int) (y * syStep));
            int srcRow = sy * srcW * 4;
            int dstRow = y * recW;
            for (int x = 0; x < recW; x++) {
                int sx = Math.min(srcW - 1, x1 + (int) (x * sxStep));
                int off = srcRow + sx * 4;
                float r = ((rgba[off] & 0xFF) / 255.0f - 0.5f) / 0.5f;
                float g = ((rgba[off + 1] & 0xFF) / 255.0f - 0.5f) / 0.5f;
                float b = ((rgba[off + 2] & 0xFF) / 255.0f - 0.5f) / 0.5f;
                int idx = dstRow + x;
                input[idx] = b;
                input[plane + idx] = g;
                input[2 * plane + idx] = r;
            }
        }

        long[] shape = new long[]{1L, 3L, REC_HEIGHT, recW};
        OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape);
        try (OrtSession.Result res = recSession.run(Collections.singletonMap(recInputName, tensor))) {
            OnnxTensor outTensor = (OnnxTensor) res.get(0);
            long[] outShape = outTensor.getInfo().getShape();
            if (outShape.length < 3) return null;
            int timesteps = (int) outShape[1];
            int classes = (int) outShape[2];
            FloatBuffer fb = outTensor.getFloatBuffer();
            fb.rewind();
            float[] logits = new float[timesteps * classes];
            fb.get(logits, 0, Math.min(logits.length, fb.remaining()));

            StringBuilder sb = new StringBuilder();
            int prevIdx = 0;
            float confSum = 0f;
            int charCount = 0;

            for (int t = 0; t < timesteps; t++) {
                int base = t * classes;
                int bestIdx = 0;
                float bestVal = logits[base];
                for (int c = 1; c < classes; c++) {
                    float v = logits[base + c];
                    if (v > bestVal) {
                        bestVal = v;
                        bestIdx = c;
                    }
                }
                if (bestIdx > 0 && bestIdx != prevIdx) {
                    if (bestIdx <= vocab.size()) {
                        sb.append(vocab.get(bestIdx - 1));
                    } else if (bestIdx == vocab.size() + 1) {
                        sb.append(' ');
                    }
                    confSum += bestVal;
                    charCount++;
                }
                prevIdx = bestIdx;
            }
            if (charCount == 0) return null;
            return new RecResult(sb.toString().trim(), confSum / charCount);
        } finally {
            tensor.close();
        }
    }

    private static File findFirstExisting(File dir, String... names) {
        for (String name : names) {
            File f = new File(dir, name);
            if (f.isFile()) return f;
        }
        return null;
    }

    private static List<String> loadVocab(File file) throws Exception {
        List<String> lines = new ArrayList<>(6700);
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static final class RecResult {
        final String text;
        final float confidence;

        RecResult(String text, float confidence) {
            this.text = text;
            this.confidence = confidence;
        }
    }
}
