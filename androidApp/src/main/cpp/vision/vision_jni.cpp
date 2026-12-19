#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <vector>

namespace {

inline bool pixelMatchesRgb(const uint8_t* rgba, int idx, int targetRgb, int tol) {
    int r = static_cast<int>(rgba[idx]);
    int g = static_cast<int>(rgba[idx + 1]);
    int b = static_cast<int>(rgba[idx + 2]);
    int tr = (targetRgb >> 16) & 0xFF;
    int tg = (targetRgb >> 8) & 0xFF;
    int tb = targetRgb & 0xFF;
    return std::abs(r - tr) <= tol && std::abs(g - tg) <= tol && std::abs(b - tb) <= tol;
}

inline uint8_t rgbaToLuma(const uint8_t* p) {
    return static_cast<uint8_t>((77 * static_cast<int>(p[0]) + 150 * static_cast<int>(p[1]) + 29 * static_cast<int>(p[2])) >> 8);
}

double computeZncc(
    const uint8_t* scrGray,
    int sW,
    int ox,
    int oy,
    const uint8_t* tmplGray,
    int tW,
    int tH,
    int step
) {
    double sumS = 0.0;
    double sumT = 0.0;
    double sumSS = 0.0;
    double sumTT = 0.0;
    double sumST = 0.0;
    int count = 0;

    for (int ty = 0; ty < tH; ty += step) {
        const uint8_t* sRow = scrGray + (oy + ty) * sW + ox;
        const uint8_t* tRow = tmplGray + ty * tW;
        for (int tx = 0; tx < tW; tx += step) {
            double s = static_cast<double>(sRow[tx]);
            double t = static_cast<double>(tRow[tx]);
            sumS += s;
            sumT += t;
            sumSS += s * s;
            sumTT += t * t;
            sumST += s * t;
            count++;
        }
    }
    if (count <= 0) return 0.0;
    double meanS = sumS / count;
    double meanT = sumT / count;
    double varS = sumSS - count * meanS * meanS;
    double varT = sumTT - count * meanT * meanT;
    if (varS <= 1e-6 && varT <= 1e-6) {
        // Both flat regions: compare mean brightness directly.
        double diff = std::abs(meanS - meanT) / 255.0;
        return std::max(0.0, 1.0 - diff);
    }
    if (varS <= 1e-6 || varT <= 1e-6) return 0.0;
    double cov = sumST - count * meanS * meanT;
    double corr = cov / std::sqrt(varS * varT);
    return std::clamp(corr, 0.0, 1.0);
}

struct Candidate {
    int x;
    int y;
    double score;
};

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_flowglass_demo_system_vision_NativeVision_nativeFindMultiColor(
    JNIEnv* env,
    jclass,
    jbyteArray jRgba,
    jint width,
    jint height,
    jint left,
    jint top,
    jint right,
    jint bottom,
    jint targetRgb,
    jint tolerance,
    jintArray jRelOffsets,
    jint step
) {
    if (!jRgba || width <= 0 || height <= 0) return -1L;
    jsize byteLen = env->GetArrayLength(jRgba);
    if (static_cast<int64_t>(byteLen) < static_cast<int64_t>(width) * height * 4) return -1L;

    int l = std::clamp(left, 0, width - 1);
    int t = std::clamp(top, 0, height - 1);
    int r = std::clamp(right, l, width - 1);
    int b = std::clamp(bottom, t, height - 1);
    int tol = std::clamp(tolerance, 0, 255);
    int stride = std::max(1, static_cast<int>(step));

    std::vector<int> rel;
    if (jRelOffsets != nullptr) {
        jsize relLen = env->GetArrayLength(jRelOffsets);
        if (relLen >= 3 && (relLen % 3 == 0)) {
            rel.resize(static_cast<size_t>(relLen));
            env->GetIntArrayRegion(jRelOffsets, 0, relLen, rel.data());
        }
    }

    jboolean isCopy = JNI_FALSE;
    auto* raw = reinterpret_cast<const uint8_t*>(env->GetPrimitiveArrayCritical(jRgba, &isCopy));
    if (!raw) return -1L;

    jlong packed = -1L;
    for (int y = t; y <= b && packed < 0; y += stride) {
        int rowBase = y * width * 4;
        for (int x = l; x <= r; x += stride) {
            if (!pixelMatchesRgb(raw, rowBase + x * 4, targetRgb, tol)) continue;
            bool allMatch = true;
            for (size_t k = 0; k + 2 < rel.size(); k += 3) {
                int rx = x + rel[k];
                int ry = y + rel[k + 1];
                int rrgb = rel[k + 2];
                if (rx < 0 || rx >= width || ry < 0 || ry >= height ||
                    !pixelMatchesRgb(raw, (ry * width + rx) * 4, rrgb, tol)) {
                    allMatch = false;
                    break;
                }
            }
            if (allMatch) {
                packed = (static_cast<jlong>(x) << 32) | (static_cast<jlong>(y) & 0xFFFFFFFFLL);
                break;
            }
        }
    }

    env->ReleasePrimitiveArrayCritical(jRgba, const_cast<uint8_t*>(raw), JNI_ABORT);
    return packed;
}

JNIEXPORT jlongArray JNICALL
Java_com_flowglass_demo_system_vision_NativeVision_nativeFindTemplate(
    JNIEnv* env,
    jclass,
    jbyteArray jScreenRgba,
    jint sW,
    jint sH,
    jbyteArray jTmplRgba,
    jint tW,
    jint tH,
    jint left,
    jint top,
    jint right,
    jint bottom,
    jdouble threshold
) {
    jlong result[4] = {0, -1, -1, 0};
    jlongArray out = env->NewLongArray(4);
    if (!out) return nullptr;

    if (!jScreenRgba || !jTmplRgba || sW <= 0 || sH <= 0 || tW <= 0 || tH <= 0 || tW > sW || tH > sH) {
        env->SetLongArrayRegion(out, 0, 4, result);
        return out;
    }
    if (static_cast<int64_t>(env->GetArrayLength(jScreenRgba)) < static_cast<int64_t>(sW) * sH * 4 ||
        static_cast<int64_t>(env->GetArrayLength(jTmplRgba)) < static_cast<int64_t>(tW) * tH * 4) {
        env->SetLongArrayRegion(out, 0, 4, result);
        return out;
    }

    int l = std::clamp(left, 0, sW - tW);
    int t = std::clamp(top, 0, sH - tH);
    int r = std::clamp(right - tW + 1, l, sW - tW);
    int b = std::clamp(bottom - tH + 1, t, sH - tH);

    std::vector<uint8_t> scrGray(static_cast<size_t>(sW) * sH);
    std::vector<uint8_t> tmplGray(static_cast<size_t>(tW) * tH);

    {
        auto* sPtr = reinterpret_cast<const uint8_t*>(env->GetPrimitiveArrayCritical(jScreenRgba, nullptr));
        if (!sPtr) {
            env->SetLongArrayRegion(out, 0, 4, result);
            return out;
        }
        size_t totalS = static_cast<size_t>(sW) * sH;
        for (size_t i = 0; i < totalS; ++i) {
            scrGray[i] = rgbaToLuma(sPtr + i * 4);
        }
        env->ReleasePrimitiveArrayCritical(jScreenRgba, const_cast<uint8_t*>(sPtr), JNI_ABORT);
    }
    {
        auto* tPtr = reinterpret_cast<const uint8_t*>(env->GetPrimitiveArrayCritical(jTmplRgba, nullptr));
        if (!tPtr) {
            env->SetLongArrayRegion(out, 0, 4, result);
            return out;
        }
        size_t totalT = static_cast<size_t>(tW) * tH;
        for (size_t i = 0; i < totalT; ++i) {
            tmplGray[i] = rgbaToLuma(tPtr + i * 4);
        }
        env->ReleasePrimitiveArrayCritical(jTmplRgba, const_cast<uint8_t*>(tPtr), JNI_ABORT);
    }

    int coarseStride = (tW >= 24 && tH >= 24) ? 4 : ((tW >= 12 && tH >= 12) ? 2 : 1);
    int tmplSampleStep = (tW >= 32 && tH >= 32) ? 2 : 1;

    constexpr size_t kMaxCandidates = 8;
    std::vector<Candidate> topCandidates;
    topCandidates.reserve(kMaxCandidates + 1);

    for (int y = t; y <= b; y += coarseStride) {
        for (int x = l; x <= r; x += coarseStride) {
            double score = computeZncc(scrGray.data(), sW, x, y, tmplGray.data(), tW, tH, tmplSampleStep);
            if (topCandidates.size() < kMaxCandidates || score > topCandidates.back().score) {
                topCandidates.push_back({x, y, score});
                std::sort(topCandidates.begin(), topCandidates.end(),
                          [](const Candidate& a, const Candidate& bCand) { return a.score > bCand.score; });
                if (topCandidates.size() > kMaxCandidates) {
                    topCandidates.pop_back();
                }
            }
        }
    }

    double bestScore = -1.0;
    int bestX = -1;
    int bestY = -1;

    for (const auto& cand : topCandidates) {
        int fx0 = std::max(l, cand.x - coarseStride);
        int fy0 = std::max(t, cand.y - coarseStride);
        int fx1 = std::min(r, cand.x + coarseStride);
        int fy1 = std::min(b, cand.y + coarseStride);
        for (int y = fy0; y <= fy1; ++y) {
            for (int x = fx0; x <= fx1; ++x) {
                double score = computeZncc(scrGray.data(), sW, x, y, tmplGray.data(), tW, tH, 1);
                if (score > bestScore) {
                    bestScore = score;
                    bestX = x;
                    bestY = y;
                }
            }
        }
    }

    if (bestScore >= threshold && bestX >= 0 && bestY >= 0) {
        result[0] = 1;
        result[1] = bestX;
        result[2] = bestY;
        result[3] = static_cast<jlong>(std::llround(bestScore * 1000.0));
    } else if (bestScore > 0.0) {
        result[3] = static_cast<jlong>(std::llround(bestScore * 1000.0));
    }

    env->SetLongArrayRegion(out, 0, 4, result);
    return out;
}

JNIEXPORT jint JNICALL
Java_com_flowglass_demo_system_vision_NativeVision_nativeRegionDiffPermille(
    JNIEnv* env,
    jclass,
    jbyteArray jRgbaA,
    jbyteArray jRgbaB,
    jint width,
    jint height,
    jint channelThreshold
) {
    if (!jRgbaA || !jRgbaB || width <= 0 || height <= 0) return 1000;
    int64_t expected = static_cast<int64_t>(width) * height * 4;
    if (env->GetArrayLength(jRgbaA) < expected || env->GetArrayLength(jRgbaB) < expected) return 1000;

    int tol = std::clamp(static_cast<int>(channelThreshold), 1, 255);
    int64_t totalPixels = static_cast<int64_t>(width) * height;
    int step = totalPixels > 250000 ? 4 : (totalPixels > 60000 ? 2 : 1);

    std::vector<uint8_t> bufA(static_cast<size_t>(expected));
    std::vector<uint8_t> bufB(static_cast<size_t>(expected));
    env->GetByteArrayRegion(jRgbaA, 0, static_cast<jsize>(expected), reinterpret_cast<jbyte*>(bufA.data()));
    env->GetByteArrayRegion(jRgbaB, 0, static_cast<jsize>(expected), reinterpret_cast<jbyte*>(bufB.data()));

    int64_t sampled = 0;
    int64_t changed = 0;
    for (int y = 0; y < height; y += step) {
        size_t row = static_cast<size_t>(y) * width * 4;
        for (int x = 0; x < width; x += step) {
            size_t idx = row + static_cast<size_t>(x) * 4;
            int dr = std::abs(static_cast<int>(bufA[idx]) - static_cast<int>(bufB[idx]));
            int dg = std::abs(static_cast<int>(bufA[idx + 1]) - static_cast<int>(bufB[idx + 1]));
            int db = std::abs(static_cast<int>(bufA[idx + 2]) - static_cast<int>(bufB[idx + 2]));
            if (dr > tol || dg > tol || db > tol) {
                changed++;
            }
            sampled++;
        }
    }
    if (sampled <= 0) return 0;
    return static_cast<jint>((changed * 1000LL) / sampled);
}

} // extern "C"
