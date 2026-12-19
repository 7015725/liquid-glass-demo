#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <vector>

#include "libyuv.h"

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

void pushCandidate(std::vector<Candidate>& top, int x, int y, double score, size_t maxCount) {
    if (top.size() < maxCount || score > top.back().score) {
        top.push_back({x, y, score});
        std::sort(top.begin(), top.end(),
                  [](const Candidate& a, const Candidate& b) { return a.score > b.score; });
        if (top.size() > maxCount) {
            top.pop_back();
        }
    }
}

} // namespace

extern "C" {

JNIEXPORT jbyteArray JNICALL
Java_com_flowglass_demo_system_vision_NativeVision_nativeRgbaToGray(
    JNIEnv* env,
    jclass,
    jbyteArray jRgba,
    jint width,
    jint height
) {
    if (!jRgba || width <= 0 || height <= 0) return nullptr;
    int64_t expected = static_cast<int64_t>(width) * height * 4;
    if (env->GetArrayLength(jRgba) < expected) return nullptr;

    int64_t graySize = static_cast<int64_t>(width) * height;
    if (graySize > 64LL * 1024 * 1024) return nullptr;

    std::vector<uint8_t> gray(static_cast<size_t>(graySize));
    auto* raw = reinterpret_cast<const uint8_t*>(env->GetPrimitiveArrayCritical(jRgba, nullptr));
    if (!raw) return nullptr;

    // Android RGBA_8888 memory layout [R, G, B, A] matches libyuv little-endian ABGR.
    int rc = libyuv::ABGRToJ400(raw, width * 4, gray.data(), width, width, height);
    env->ReleasePrimitiveArrayCritical(jRgba, const_cast<uint8_t*>(raw), JNI_ABORT);
    if (rc != 0) return nullptr;

    jbyteArray out = env->NewByteArray(static_cast<jsize>(graySize));
    if (!out) return nullptr;
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(graySize), reinterpret_cast<const jbyte*>(gray.data()));
    return out;
}

JNIEXPORT jbyteArray JNICALL
Java_com_flowglass_demo_system_vision_NativeVision_nativeCropScaleRgba(
    JNIEnv* env,
    jclass,
    jbyteArray jRgba,
    jint srcW,
    jint srcH,
    jint left,
    jint top,
    jint cropW,
    jint cropH,
    jint dstW,
    jint dstH
) {
    if (!jRgba || srcW <= 0 || srcH <= 0 || cropW <= 0 || cropH <= 0 || dstW <= 0 || dstH <= 0) {
        return nullptr;
    }
    if (left < 0 || top < 0 || left + cropW > srcW || top + cropH > srcH) {
        return nullptr;
    }
    int64_t srcBytes = static_cast<int64_t>(srcW) * srcH * 4;
    int64_t dstBytes = static_cast<int64_t>(dstW) * dstH * 4;
    if (env->GetArrayLength(jRgba) < srcBytes || dstBytes > 64LL * 1024 * 1024) {
        return nullptr;
    }

    std::vector<uint8_t> dst(static_cast<size_t>(dstBytes));
    auto* raw = reinterpret_cast<const uint8_t*>(env->GetPrimitiveArrayCritical(jRgba, nullptr));
    if (!raw) return nullptr;

    const uint8_t* cropOrigin = raw + (static_cast<size_t>(top) * srcW + left) * 4;
    // ARGBScale operates identically per 8-bit lane for any 4-byte-per-pixel RGBA/ARGB layout.
    libyuv::FilterMode mode = (dstW < cropW && dstH < cropH)
        ? libyuv::kFilterBox
        : libyuv::kFilterBilinear;
    int rc = libyuv::ARGBScale(
        cropOrigin, srcW * 4, cropW, cropH,
        dst.data(), dstW * 4, dstW, dstH,
        mode
    );
    env->ReleasePrimitiveArrayCritical(jRgba, const_cast<uint8_t*>(raw), JNI_ABORT);
    if (rc != 0) return nullptr;

    jbyteArray out = env->NewByteArray(static_cast<jsize>(dstBytes));
    if (!out) return nullptr;
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(dstBytes), reinterpret_cast<const jbyte*>(dst.data()));
    return out;
}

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

    // Only convert the active search ROI of the screen to grayscale via libyuv NEON.
    int roiW = (r - l) + tW;
    int roiH = (b - t) + tH;
    std::vector<uint8_t> roiGray(static_cast<size_t>(roiW) * roiH);
    std::vector<uint8_t> tmplGray(static_cast<size_t>(tW) * tH);

    {
        auto* sPtr = reinterpret_cast<const uint8_t*>(env->GetPrimitiveArrayCritical(jScreenRgba, nullptr));
        if (!sPtr) {
            env->SetLongArrayRegion(out, 0, 4, result);
            return out;
        }
        const uint8_t* roiOrigin = sPtr + (static_cast<size_t>(t) * sW + l) * 4;
        libyuv::ABGRToJ400(roiOrigin, sW * 4, roiGray.data(), roiW, roiW, roiH);
        env->ReleasePrimitiveArrayCritical(jScreenRgba, const_cast<uint8_t*>(sPtr), JNI_ABORT);
    }
    {
        auto* tPtr = reinterpret_cast<const uint8_t*>(env->GetPrimitiveArrayCritical(jTmplRgba, nullptr));
        if (!tPtr) {
            env->SetLongArrayRegion(out, 0, 4, result);
            return out;
        }
        libyuv::ABGRToJ400(tPtr, tW * 4, tmplGray.data(), tW, tW, tH);
        env->ReleasePrimitiveArrayCritical(jTmplRgba, const_cast<uint8_t*>(tPtr), JNI_ABORT);
    }

    constexpr size_t kMaxCandidates = 8;
    std::vector<Candidate> topCandidates;
    topCandidates.reserve(kMaxCandidates + 1);

    int maxOx = roiW - tW;
    int maxOy = roiH - tH;

    // Build a 1/4 or 1/2 grayscale pyramid with libyuv::ScalePlane for fast coarse matching.
    int pyrScale = 1;
    if (tW >= 48 && tH >= 48 && roiW >= 96 && roiH >= 96) {
        pyrScale = 4;
    } else if (tW >= 24 && tH >= 24 && roiW >= 48 && roiH >= 48) {
        pyrScale = 2;
    }

    int refineRadius = pyrScale;
    if (pyrScale > 1) {
        int pRoiW = std::max(1, roiW / pyrScale);
        int pRoiH = std::max(1, roiH / pyrScale);
        int pTW = std::max(1, tW / pyrScale);
        int pTH = std::max(1, tH / pyrScale);
        if (pTW <= pRoiW && pTH <= pRoiH) {
            std::vector<uint8_t> pRoi(static_cast<size_t>(pRoiW) * pRoiH);
            std::vector<uint8_t> pTmpl(static_cast<size_t>(pTW) * pTH);
            libyuv::ScalePlane(roiGray.data(), roiW, roiW, roiH,
                               pRoi.data(), pRoiW, pRoiW, pRoiH, libyuv::kFilterBox);
            libyuv::ScalePlane(tmplGray.data(), tW, tW, tH,
                               pTmpl.data(), pTW, pTW, pTH, libyuv::kFilterBox);

            int pMaxX = pRoiW - pTW;
            int pMaxY = pRoiH - pTH;
            for (int py = 0; py <= pMaxY; ++py) {
                for (int px = 0; px <= pMaxX; ++px) {
                    double score = computeZncc(pRoi.data(), pRoiW, px, py, pTmpl.data(), pTW, pTH, 1);
                    pushCandidate(topCandidates, px * pyrScale, py * pyrScale, score, kMaxCandidates);
                }
            }
            refineRadius = pyrScale + 1;
        }
    }

    if (topCandidates.empty()) {
        int coarseStride = (tW >= 12 && tH >= 12) ? 2 : 1;
        refineRadius = coarseStride;
        for (int oy = 0; oy <= maxOy; oy += coarseStride) {
            for (int ox = 0; ox <= maxOx; ox += coarseStride) {
                double score = computeZncc(roiGray.data(), roiW, ox, oy, tmplGray.data(), tW, tH, 1);
                pushCandidate(topCandidates, ox, oy, score, kMaxCandidates);
            }
        }
    }

    double bestScore = -1.0;
    int bestOx = -1;
    int bestOy = -1;

    for (const auto& cand : topCandidates) {
        int fx0 = std::max(0, cand.x - refineRadius);
        int fy0 = std::max(0, cand.y - refineRadius);
        int fx1 = std::min(maxOx, cand.x + refineRadius);
        int fy1 = std::min(maxOy, cand.y + refineRadius);
        for (int oy = fy0; oy <= fy1; ++oy) {
            for (int ox = fx0; ox <= fx1; ++ox) {
                double score = computeZncc(roiGray.data(), roiW, ox, oy, tmplGray.data(), tW, tH, 1);
                if (score > bestScore) {
                    bestScore = score;
                    bestOx = ox;
                    bestOy = oy;
                }
            }
        }
    }

    if (bestScore >= threshold && bestOx >= 0 && bestOy >= 0) {
        result[0] = 1;
        result[1] = l + bestOx;
        result[2] = t + bestOy;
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
