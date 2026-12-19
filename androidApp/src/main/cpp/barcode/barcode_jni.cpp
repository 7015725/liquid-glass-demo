#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "Barcode.h"
#include "BinaryBitmap.h"
#include "HybridBinarizer.h"
#include "ImageView.h"
#include "ReaderOptions.h"
#include "oned/ODReader.h"
#include "qrcode/QRReader.h"

namespace {

// Decodes QR / Micro-QR / RM-QR and 1D linear barcodes via zxing-cpp's public reader
// entry points. A trimmed subset of readers keeps the shipped .so compact.
ZXing::Barcodes readSelected(
    const ZXing::ImageView& image,
    const ZXing::ReaderOptions& options,
    int maxSymbols
) {
    ZXing::Barcodes results;
    if (maxSymbols <= 0) return results;

    int remaining = maxSymbols;
    const ZXing::QRCode::Reader qrReader(options, true);
    const ZXing::OneD::Reader oneDReader(options);

    const int invertAttempts = options.tryInvert() ? 1 : 0;
    for (int invert = 0; invert <= invertAttempts && remaining > 0; ++invert) {
        ZXing::HybridBinarizer bitmap(image);
        if (invert) bitmap.invert();

        auto qrResults = qrReader.decode(bitmap, remaining);
        for (auto& barcode : qrResults) {
            if (!barcode.isValid()) continue;
            results.push_back(std::move(barcode));
            if (--remaining <= 0) return results;
        }

        // OneD linear readers do not support inverted luminance images.
        if (bitmap.inverted()) continue;

        auto oneDResults = oneDReader.decode(bitmap, remaining);
        for (auto& barcode : oneDResults) {
            if (!barcode.isValid()) continue;
            results.push_back(std::move(barcode));
            if (--remaining <= 0) return results;
        }
    }
    return results;
}

} // namespace

extern "C" {

JNIEXPORT jobjectArray JNICALL
Java_com_flowglass_demo_system_vision_NativeBarcode_nativeDecodeRgba(
    JNIEnv* env,
    jclass,
    jbyteArray jRgba,
    jint width,
    jint height,
    jboolean tryHarder,
    jboolean tryRotate,
    jboolean tryInvert,
    jint maxSymbols
) {
    if (!jRgba || width <= 0 || height <= 0) return nullptr;
    int64_t expected = static_cast<int64_t>(width) * height * 4;
    if (env->GetArrayLength(jRgba) < expected) return nullptr;

    std::vector<uint8_t> buffer(static_cast<size_t>(expected));
    env->GetByteArrayRegion(
        jRgba,
        0,
        static_cast<jsize>(expected),
        reinterpret_cast<jbyte*>(buffer.data())
    );

    ZXing::ImageView image(buffer.data(), width, height, ZXing::ImageFormat::RGBA);
    ZXing::ReaderOptions options;
    options.setTryHarder(tryHarder == JNI_TRUE);
    options.setTryRotate(tryRotate == JNI_TRUE);
    options.setTryInvert(tryInvert == JNI_TRUE);
    const int limit = std::clamp<int>(maxSymbols, 1, 32);
    options.setMaxNumberOfSymbols(static_cast<uint8_t>(limit));

    ZXing::Barcodes barcodes = readSelected(image, options, limit);

    std::vector<std::string> encoded;
    encoded.reserve(barcodes.size());
    for (const auto& bc : barcodes) {
        if (!bc.isValid()) continue;
        std::string format = ZXing::ToString(bc.format());
        const auto& pos = bc.position();
        int cx = (pos.topLeft().x + pos.topRight().x + pos.bottomRight().x + pos.bottomLeft().x) / 4;
        int cy = (pos.topLeft().y + pos.topRight().y + pos.bottomRight().y + pos.bottomLeft().y) / 4;
        std::string text = bc.text();
        std::string rec;
        rec.reserve(format.size() + text.size() + 32);
        rec.append(format);
        rec.push_back('\x1F');
        rec.append(std::to_string(cx));
        rec.push_back('\x1F');
        rec.append(std::to_string(cy));
        rec.push_back('\x1F');
        rec.append(text);
        encoded.push_back(std::move(rec));
    }

    jclass byteArrayClass = env->FindClass("[B");
    if (!byteArrayClass) return nullptr;
    jobjectArray out = env->NewObjectArray(static_cast<jsize>(encoded.size()), byteArrayClass, nullptr);
    if (!out) return nullptr;

    for (size_t i = 0; i < encoded.size(); ++i) {
        const auto& item = encoded[i];
        jbyteArray arr = env->NewByteArray(static_cast<jsize>(item.size()));
        if (!arr) continue;
        if (!item.empty()) {
            env->SetByteArrayRegion(
                arr,
                0,
                static_cast<jsize>(item.size()),
                reinterpret_cast<const jbyte*>(item.data())
            );
        }
        env->SetObjectArrayElement(out, static_cast<jsize>(i), arr);
        env->DeleteLocalRef(arr);
    }
    return out;
}

} // extern "C"
