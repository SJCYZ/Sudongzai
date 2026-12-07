#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "EndfieldVisionJNI", __VA_ARGS__)

namespace {

constexpr float kPadVal = 114.0f / 255.0f;
constexpr float kInv255 = 1.0f / 255.0f;

struct RawBox {
    int cls;
    float score;
    float x1;
    float y1;
    float x2;
    float y2;
};

inline float computeIoU(const RawBox& a, const RawBox& b) {
    const float ix1 = std::max(a.x1, b.x1);
    const float iy1 = std::max(a.y1, b.y1);
    const float ix2 = std::min(a.x2, b.x2);
    const float iy2 = std::min(a.y2, b.y2);
    const float iw = std::max(0.0f, ix2 - ix1);
    const float ih = std::max(0.0f, iy2 - iy1);
    const float inter = iw * ih;
    if (inter <= 0.0f) return 0.0f;
    const float areaA = std::max(0.0f, a.x2 - a.x1) * std::max(0.0f, a.y2 - a.y1);
    const float areaB = std::max(0.0f, b.x2 - b.x1) * std::max(0.0f, b.y2 - b.y1);
    const float denom = areaA + areaB - inter;
    return denom > 0.0f ? (inter / denom) : 0.0f;
}

} // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_endfield_combatassist_vision_NativeVision_nativeRgbaToYoloTensor(
    JNIEnv* env,
    jobject /* thiz */,
    jobject rgbaBuffer,
    jint width,
    jint height,
    jint rowStride,
    jint pixelStride,
    jobject outNchwBuffer,
    jint targetW,
    jint targetH,
    jboolean fillPadding,
    jfloatArray outLetterboxMeta
) {
    auto* src = static_cast<const uint8_t*>(env->GetDirectBufferAddress(rgbaBuffer));
    auto* dst = static_cast<float*>(env->GetDirectBufferAddress(outNchwBuffer));
    const jlong srcCap = env->GetDirectBufferCapacity(rgbaBuffer);
    const jlong dstCap = env->GetDirectBufferCapacity(outNchwBuffer);
    const jlong requiredSrcBytes = static_cast<jlong>(height - 1) * rowStride + static_cast<jlong>(width) * pixelStride;
    // outNchwBuffer is a java.nio.FloatBuffer, so GetDirectBufferCapacity returns float element count.
    const jlong requiredDstFloats = static_cast<jlong>(3) * targetW * targetH;

    float errCode = 0.0f;
    if (!src || !dst) {
        errCode = -1.0f;
        LOGW("nativeRgbaToYoloTensor: null direct buffer src=%p dst=%p", src, dst);
    } else if (width <= 0 || height <= 0 || targetW <= 0 || targetH <= 0 || pixelStride < 3 || rowStride < width * pixelStride) {
        errCode = -2.0f;
        LOGW("nativeRgbaToYoloTensor: invalid dims w=%d h=%d target=%dx%d rowStride=%d pixelStride=%d",
             width, height, targetW, targetH, rowStride, pixelStride);
    } else if (srcCap < requiredSrcBytes) {
        errCode = -3.0f;
        LOGW("nativeRgbaToYoloTensor: srcCap=%lld < requiredSrcBytes=%lld",
             static_cast<long long>(srcCap), static_cast<long long>(requiredSrcBytes));
    } else if (dstCap < requiredDstFloats) {
        errCode = -4.0f;
        LOGW("nativeRgbaToYoloTensor: dstCap=%lld < requiredDstFloats=%lld",
             static_cast<long long>(dstCap), static_cast<long long>(requiredDstFloats));
    }

    if (errCode < 0.0f) {
        if (outLetterboxMeta && env->GetArrayLength(outLetterboxMeta) >= 3) {
            float meta[3] = {errCode, 0.0f, 0.0f};
            env->SetFloatArrayRegion(outLetterboxMeta, 0, 3, meta);
        }
        return;
    }

    const double scale = std::min(
        std::min(static_cast<double>(targetW) / width, static_cast<double>(targetH) / height),
        1.0
    );
    const int resizedW = std::max(1, static_cast<int>(std::floor(width * scale)));
    const int resizedH = std::max(1, static_cast<int>(std::floor(height * scale)));
    const int padLeft = (targetW - resizedW) / 2;
    const int padTop = (targetH - resizedH) / 2;

    const int planeSize = targetW * targetH;
    if (fillPadding == JNI_TRUE) {
        std::fill_n(dst, 3 * planeSize, kPadVal);
    }

    float* dstR = dst;
    float* dstG = dst + planeSize;
    float* dstB = dst + 2 * planeSize;

    // Fast path: ImageReader already hardware-scaled image within targetW x targetH (scale == 1.0).
    if (resizedW == width && resizedH == height) {
        for (int y = 0; y < height; ++y) {
            const uint8_t* __restrict__ srcRow = src + static_cast<size_t>(y) * rowStride;
            const int dstRowOffset = (padTop + y) * targetW + padLeft;
            float* __restrict__ rRow = dstR + dstRowOffset;
            float* __restrict__ gRow = dstG + dstRowOffset;
            float* __restrict__ bRow = dstB + dstRowOffset;
            if (pixelStride == 4) {
                for (int x = 0; x < width; ++x) {
                    const uint8_t* px = srcRow + x * 4;
                    rRow[x] = px[0] * kInv255;
                    gRow[x] = px[1] * kInv255;
                    bRow[x] = px[2] * kInv255;
                }
            } else {
                for (int x = 0; x < width; ++x) {
                    const uint8_t* px = srcRow + x * pixelStride;
                    rRow[x] = px[0] * kInv255;
                    gRow[x] = px[1] * kInv255;
                    bRow[x] = px[2] * kInv255;
                }
            }
        }
    } else {
        // Bilinear fallback if source dimensions exceed targetW x targetH.
        const float invScaleX = static_cast<float>(width) / resizedW;
        const float invScaleY = static_cast<float>(height) / resizedH;
        for (int dy = 0; dy < resizedH; ++dy) {
            const float syF = std::clamp((dy + 0.5f) * invScaleY - 0.5f, 0.0f, static_cast<float>(height - 1));
            const int sy0 = static_cast<int>(syF);
            const int sy1 = std::min(sy0 + 1, height - 1);
            const float fy = syF - sy0;
            const uint8_t* row0 = src + static_cast<size_t>(sy0) * rowStride;
            const uint8_t* row1 = src + static_cast<size_t>(sy1) * rowStride;
            const int dstRowOffset = (padTop + dy) * targetW + padLeft;
            for (int dx = 0; dx < resizedW; ++dx) {
                const float sxF = std::clamp((dx + 0.5f) * invScaleX - 0.5f, 0.0f, static_cast<float>(width - 1));
                const int sx0 = static_cast<int>(sxF);
                const int sx1 = std::min(sx0 + 1, width - 1);
                const float fx = sxF - sx0;

                const uint8_t* p00 = row0 + sx0 * pixelStride;
                const uint8_t* p01 = row0 + sx1 * pixelStride;
                const uint8_t* p10 = row1 + sx0 * pixelStride;
                const uint8_t* p11 = row1 + sx1 * pixelStride;

                const float w00 = (1.0f - fx) * (1.0f - fy);
                const float w01 = fx * (1.0f - fy);
                const float w10 = (1.0f - fx) * fy;
                const float w11 = fx * fy;

                const int idx = dstRowOffset + dx;
                dstR[idx] = (p00[0] * w00 + p01[0] * w01 + p10[0] * w10 + p11[0] * w11) * kInv255;
                dstG[idx] = (p00[1] * w00 + p01[1] * w01 + p10[1] * w10 + p11[1] * w11) * kInv255;
                dstB[idx] = (p00[2] * w00 + p01[2] * w01 + p10[2] * w10 + p11[2] * w11) * kInv255;
            }
        }
    }

    if (outLetterboxMeta && env->GetArrayLength(outLetterboxMeta) >= 3) {
        float meta[3] = {static_cast<float>(scale), static_cast<float>(padLeft), static_cast<float>(padTop)};
        env->SetFloatArrayRegion(outLetterboxMeta, 0, 3, meta);
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_endfield_combatassist_vision_NativeVision_nativeDecodeYolo11(
    JNIEnv* env,
    jobject /* thiz */,
    jobject outputBuffer,
    jint numClasses,
    jint numAnchors,
    jfloat confThreshold,
    jfloat iouThreshold,
    jfloat scale,
    jfloat padLeft,
    jfloat padTop,
    jint srcW,
    jint srcH,
    jfloatArray outStats
) {
    auto writeStat = [&](float v) {
        if (outStats && env->GetArrayLength(outStats) >= 1) {
            env->SetFloatArrayRegion(outStats, 0, 1, &v);
        }
    };

    auto* data = static_cast<const float*>(env->GetDirectBufferAddress(outputBuffer));
    const jlong outCap = env->GetDirectBufferCapacity(outputBuffer);
    // outputBuffer is a java.nio.FloatBuffer, so GetDirectBufferCapacity returns float element count.
    const jlong requiredOutFloats = static_cast<jlong>(4 + numClasses) * numAnchors;

    if (!data) {
        LOGW("nativeDecodeYolo11: null direct outputBuffer");
        writeStat(-11.0f);
        return env->NewFloatArray(0);
    }
    if (numClasses <= 0 || numAnchors <= 0 || scale <= 0.0f || srcW <= 0 || srcH <= 0) {
        LOGW("nativeDecodeYolo11: invalid params classes=%d anchors=%d scale=%.4f src=%dx%d",
             numClasses, numAnchors, scale, srcW, srcH);
        writeStat(-12.0f);
        return env->NewFloatArray(0);
    }
    if (outCap < requiredOutFloats) {
        LOGW("nativeDecodeYolo11: outCap=%lld < requiredOutFloats=%lld",
             static_cast<long long>(outCap), static_cast<long long>(requiredOutFloats));
        writeStat(-13.0f);
        return env->NewFloatArray(0);
    }

    // Output layout is [1, 4 + numClasses, numAnchors]:
    // row 0=cx, row 1=cy, row 2=w, row 3=h, row 4..4+C-1 = class scores.
    const float* rowCx = data;
    const float* rowCy = data + numAnchors;
    const float* rowW = data + 2 * numAnchors;
    const float* rowH = data + 3 * numAnchors;

    std::vector<RawBox> candidates;
    candidates.reserve(64);

    const float invScaleW = 1.0f / (scale * srcW);
    const float invScaleH = 1.0f / (scale * srcH);
    float maxRawScore = 0.0f;

    for (int i = 0; i < numAnchors; ++i) {
        int bestCls = -1;
        float bestScore = confThreshold;
        for (int c = 0; c < numClasses; ++c) {
            const float s = data[(4 + c) * numAnchors + i];
            if (s > maxRawScore) {
                maxRawScore = s;
            }
            if (s >= bestScore) {
                bestScore = s;
                bestCls = c;
            }
        }
        if (bestCls < 0) continue;

        const float cx = rowCx[i] - padLeft;
        const float cy = rowCy[i] - padTop;
        const float halfW = rowW[i] * 0.5f;
        const float halfH = rowH[i] * 0.5f;

        const float nx1 = std::clamp((cx - halfW) * invScaleW, 0.0f, 1.0f);
        const float ny1 = std::clamp((cy - halfH) * invScaleH, 0.0f, 1.0f);
        const float nx2 = std::clamp((cx + halfW) * invScaleW, 0.0f, 1.0f);
        const float ny2 = std::clamp((cy + halfH) * invScaleH, 0.0f, 1.0f);
        if (nx2 <= nx1 || ny2 <= ny1) continue;

        candidates.push_back(RawBox{bestCls, bestScore, nx1, ny1, nx2, ny2});
    }

    writeStat(maxRawScore);

    if (candidates.empty()) {
        return env->NewFloatArray(0);
    }

    std::sort(candidates.begin(), candidates.end(), [](const RawBox& a, const RawBox& b) {
        return a.score > b.score;
    });

    std::vector<RawBox> kept;
    kept.reserve(candidates.size());
    std::vector<bool> suppressed(candidates.size(), false);

    for (size_t i = 0; i < candidates.size(); ++i) {
        if (suppressed[i]) continue;
        const RawBox& a = candidates[i];
        kept.push_back(a);
        for (size_t j = i + 1; j < candidates.size(); ++j) {
            if (suppressed[j]) continue;
            if (candidates[j].cls != a.cls) continue; // Per-class NMS.
            if (computeIoU(a, candidates[j]) > iouThreshold) {
                suppressed[j] = true;
            }
        }
    }

    const int count = static_cast<int>(kept.size());
    jfloatArray result = env->NewFloatArray(count * 6);
    if (!result) return nullptr;

    std::vector<float> flat;
    flat.reserve(count * 6);
    for (const RawBox& b : kept) {
        flat.push_back(static_cast<float>(b.cls));
        flat.push_back(b.score);
        flat.push_back(b.x1);
        flat.push_back(b.y1);
        flat.push_back(b.x2);
        flat.push_back(b.y2);
    }
    env->SetFloatArrayRegion(result, 0, count * 6, flat.data());
    return result;
}
