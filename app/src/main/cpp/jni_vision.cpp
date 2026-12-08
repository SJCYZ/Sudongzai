#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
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
    jobject outTensorBuffer,
    jint targetW,
    jint targetH,
    jboolean fillPadding,
    jfloatArray outLetterboxMeta,
    jfloatArray maskNormRect,
    jboolean interleaved
) {
    auto writeErr = [&](float code) {
        if (outLetterboxMeta && env->GetArrayLength(outLetterboxMeta) >= 3) {
            float meta[3] = {code, 0.0f, 0.0f};
            env->SetFloatArrayRegion(outLetterboxMeta, 0, 3, meta);
        }
    };

    if (!rgbaBuffer || !outTensorBuffer) {
        LOGW("nativeRgbaToYoloTensor: null jobject buffer");
        writeErr(-1.0f);
        return;
    }

    auto* src = static_cast<const uint8_t*>(env->GetDirectBufferAddress(rgbaBuffer));
    auto* dst = static_cast<float*>(env->GetDirectBufferAddress(outTensorBuffer));
    const jlong srcCap = env->GetDirectBufferCapacity(rgbaBuffer);
    const jlong dstCap = env->GetDirectBufferCapacity(outTensorBuffer);

    if (!src || !dst) {
        LOGW("nativeRgbaToYoloTensor: null direct buffer src=%p dst=%p", src, dst);
        writeErr(-1.0f);
        return;
    }
    if (width <= 0 || height <= 0 || targetW <= 0 || targetH <= 0 || pixelStride < 3 ||
        static_cast<int64_t>(rowStride) < static_cast<int64_t>(width) * static_cast<int64_t>(pixelStride)) {
        LOGW("nativeRgbaToYoloTensor: invalid dims w=%d h=%d target=%dx%d rowStride=%d pixelStride=%d",
             width, height, targetW, targetH, rowStride, pixelStride);
        writeErr(-2.0f);
        return;
    }

    const int64_t requiredSrcBytes =
        static_cast<int64_t>(height - 1) * static_cast<int64_t>(rowStride) +
        static_cast<int64_t>(width) * static_cast<int64_t>(pixelStride);
    const int64_t planeSize = static_cast<int64_t>(targetW) * static_cast<int64_t>(targetH);
    const int64_t requiredDstFloats = 3LL * planeSize;

    if (srcCap < requiredSrcBytes) {
        LOGW("nativeRgbaToYoloTensor: srcCap=%lld < requiredSrcBytes=%lld",
             static_cast<long long>(srcCap), static_cast<long long>(requiredSrcBytes));
        writeErr(-3.0f);
        return;
    }
    if (dstCap < requiredDstFloats) {
        LOGW("nativeRgbaToYoloTensor: dstCap=%lld < requiredDstFloats=%lld",
             static_cast<long long>(dstCap), static_cast<long long>(requiredDstFloats));
        writeErr(-4.0f);
        return;
    }

    // Match QNN calibration letterbox_rgb (do not clamp scale <= 1.0 when targetW/H > source frame, e.g. 1280x640).
    const double scale = std::min(
        static_cast<double>(targetW) / width,
        static_cast<double>(targetH) / height
    );
    const int resizedW = std::max(1, static_cast<int>(std::floor(width * scale)));
    const int resizedH = std::max(1, static_cast<int>(std::floor(height * scale)));
    const int padLeft = (targetW - resizedW) / 2;
    const int padTop = (targetH - resizedH) / 2;

    if (fillPadding == JNI_TRUE) {
        std::fill_n(dst, static_cast<size_t>(requiredDstFloats), kPadVal);
    }

    const size_t strideBytes = static_cast<size_t>(rowStride);
    const size_t pxStride = static_cast<size_t>(pixelStride);
    const size_t targetWSize = static_cast<size_t>(targetW);

    auto writeRgb = [&]<bool nhwc>() {
        constexpr size_t step = nhwc ? 3 : 1;
        const size_t channelStride = nhwc ? 1 : static_cast<size_t>(planeSize);
        float* r = dst;
        float* g = dst + channelStride;
        float* b = dst + 2 * channelStride;
        if (resizedW == width && resizedH == height) {
            for (int y = 0; y < height; ++y) {
                const uint8_t* __restrict__ srcRow = src + static_cast<size_t>(y) * strideBytes;
                const size_t dstRowOffset = static_cast<size_t>(padTop + y) * targetWSize + static_cast<size_t>(padLeft);
                auto copyRow = [&](size_t srcStep) {
                    for (int x = 0; x < width; ++x) {
                        const uint8_t* px = srcRow + static_cast<size_t>(x) * srcStep;
                        const size_t idx = (dstRowOffset + x) * step;
                        r[idx] = px[0] * kInv255;
                        g[idx] = px[1] * kInv255;
                        b[idx] = px[2] * kInv255;
                    }
                };
                if (pxStride == 4) copyRow(4);
                else copyRow(pxStride);
            }
        } else {
            const float invScaleX = static_cast<float>(width) / resizedW;
            const float invScaleY = static_cast<float>(height) / resizedH;
            for (int dy = 0; dy < resizedH; ++dy) {
                const float syF = std::clamp((dy + 0.5f) * invScaleY - 0.5f, 0.0f, static_cast<float>(height - 1));
                const int sy0 = static_cast<int>(syF);
                const int sy1 = std::min(sy0 + 1, height - 1);
                const float fy = syF - sy0;
                const uint8_t* row0 = src + static_cast<size_t>(sy0) * strideBytes;
                const uint8_t* row1 = src + static_cast<size_t>(sy1) * strideBytes;
                const size_t dstRowOffset = static_cast<size_t>(padTop + dy) * targetWSize + static_cast<size_t>(padLeft);
                for (int dx = 0; dx < resizedW; ++dx) {
                    const float sxF = std::clamp((dx + 0.5f) * invScaleX - 0.5f, 0.0f, static_cast<float>(width - 1));
                    const int sx0 = static_cast<int>(sxF);
                    const int sx1 = std::min(sx0 + 1, width - 1);
                    const float fx = sxF - sx0;

                    const uint8_t* p00 = row0 + static_cast<size_t>(sx0) * pxStride;
                    const uint8_t* p01 = row0 + static_cast<size_t>(sx1) * pxStride;
                    const uint8_t* p10 = row1 + static_cast<size_t>(sx0) * pxStride;
                    const uint8_t* p11 = row1 + static_cast<size_t>(sx1) * pxStride;

                    const float w00 = (1.0f - fx) * (1.0f - fy);
                    const float w01 = fx * (1.0f - fy);
                    const float w10 = (1.0f - fx) * fy;
                    const float w11 = fx * fy;

                    const size_t idx = dstRowOffset + static_cast<size_t>(dx);
                    r[idx * step] = (p00[0] * w00 + p01[0] * w01 + p10[0] * w10 + p11[0] * w11) * kInv255;
                    g[idx * step] = (p00[1] * w00 + p01[1] * w01 + p10[1] * w10 + p11[1] * w11) * kInv255;
                    b[idx * step] = (p00[2] * w00 + p01[2] * w01 + p10[2] * w10 + p11[2] * w11) * kInv255;
                }
            }
        }
    };
    if (interleaved) writeRgb.operator()<true>();
    else writeRgb.operator()<false>();

    // Mask out our own floating control / debug HUD overlays in normalized [0..1] screen coords
    // (accepting 4*k packed floats [nx1, ny1, nx2, ny2, ...]) with neutral letterbox gray (114/255)
    // before YOLO runs so overlays can never be misdetected as game UI.
    if (maskNormRect) {
        const jsize maskLen = env->GetArrayLength(maskNormRect);
        if (maskLen >= 4) {
            std::vector<float> masks(static_cast<size_t>(maskLen), 0.0f);
            env->GetFloatArrayRegion(maskNormRect, 0, maskLen, masks.data());
            for (jsize r = 0; r + 3 < maskLen; r += 4) {
                const float x0 = masks[static_cast<size_t>(r)];
                const float y0 = masks[static_cast<size_t>(r + 1)];
                const float x1 = masks[static_cast<size_t>(r + 2)];
                const float y1 = masks[static_cast<size_t>(r + 3)];
                if (!std::isfinite(x0) || !std::isfinite(y0) ||
                    !std::isfinite(x1) || !std::isfinite(y1) ||
                    x1 <= x0 || y1 <= y0) {
                    continue;
                }
                const int mx1 = std::clamp(
                    padLeft + static_cast<int>(std::floor(x0 * resizedW)),
                    padLeft, padLeft + resizedW);
                const int my1 = std::clamp(
                    padTop + static_cast<int>(std::floor(y0 * resizedH)),
                    padTop, padTop + resizedH);
                const int mx2 = std::clamp(
                    padLeft + static_cast<int>(std::ceil(x1 * resizedW)),
                    padLeft, padLeft + resizedW);
                const int my2 = std::clamp(
                    padTop + static_cast<int>(std::ceil(y1 * resizedH)),
                    padTop, padTop + resizedH);
                const int spanW = mx2 - mx1;
                if (spanW > 0 && my2 > my1) {
                    for (int y = my1; y < my2; ++y) {
                        const size_t off = static_cast<size_t>(y) * targetWSize + static_cast<size_t>(mx1);
                        if (interleaved) {
                            std::fill_n(dst + off * 3, static_cast<size_t>(spanW) * 3, kPadVal);
                        } else {
                            for (size_t c = 0; c < 3; ++c) {
                                std::fill_n(dst + c * planeSize + off, static_cast<size_t>(spanW), kPadVal);
                            }
                        }
                    }
                }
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

    if (!outputBuffer) {
        LOGW("nativeDecodeYolo11: null outputBuffer jobject");
        writeStat(-11.0f);
        return env->NewFloatArray(0);
    }
    auto* data = static_cast<const float*>(env->GetDirectBufferAddress(outputBuffer));
    const jlong outCap = env->GetDirectBufferCapacity(outputBuffer);
    if (!data) {
        LOGW("nativeDecodeYolo11: null direct outputBuffer");
        writeStat(-11.0f);
        return env->NewFloatArray(0);
    }
    if (numClasses <= 0 || numAnchors <= 0 || srcW <= 0 || srcH <= 0 ||
        !std::isfinite(scale) || scale <= 0.0f ||
        !std::isfinite(padLeft) || !std::isfinite(padTop) ||
        !std::isfinite(confThreshold) || !std::isfinite(iouThreshold)) {
        LOGW("nativeDecodeYolo11: invalid params classes=%d anchors=%d scale=%.4f src=%dx%d",
             numClasses, numAnchors, scale, srcW, srcH);
        writeStat(-12.0f);
        return env->NewFloatArray(0);
    }

    const int64_t channels = 4LL + static_cast<int64_t>(numClasses);
    const int64_t anchors64 = static_cast<int64_t>(numAnchors);
    const int64_t requiredOutFloats = channels * anchors64;
    if (outCap < requiredOutFloats) {
        LOGW("nativeDecodeYolo11: outCap=%lld < requiredOutFloats=%lld",
             static_cast<long long>(outCap), static_cast<long long>(requiredOutFloats));
        writeStat(-13.0f);
        return env->NewFloatArray(0);
    }

    const size_t anchorStride = static_cast<size_t>(anchors64);
    const float* rowCx = data;
    const float* rowCy = data + anchorStride;
    const float* rowW = data + 2 * anchorStride;
    const float* rowH = data + 3 * anchorStride;

    std::vector<RawBox> candidates;
    candidates.reserve(64);

    const float invScaleW = 1.0f / (scale * static_cast<float>(srcW));
    const float invScaleH = 1.0f / (scale * static_cast<float>(srcH));
    if (!std::isfinite(invScaleW) || !std::isfinite(invScaleH)) {
        writeStat(-12.0f);
        return env->NewFloatArray(0);
    }
    float maxRawScore = 0.0f;

    for (size_t i = 0; i < anchorStride; ++i) {
        int bestCls = -1;
        float bestScore = confThreshold;
        for (int c = 0; c < numClasses; ++c) {
            const float s = data[(4 + static_cast<size_t>(c)) * anchorStride + i];
            if (!std::isfinite(s)) continue;
            if (s > maxRawScore) {
                maxRawScore = s;
            }
            if (s >= bestScore) {
                bestScore = s;
                bestCls = c;
            }
        }
        if (bestCls < 0) continue;

        const float rawCx = rowCx[i];
        const float rawCy = rowCy[i];
        const float rawW = rowW[i];
        const float rawH = rowH[i];
        if (!std::isfinite(rawCx) || !std::isfinite(rawCy) ||
            !std::isfinite(rawW) || !std::isfinite(rawH) ||
            rawW <= 0.0f || rawH <= 0.0f) {
            continue;
        }

        const float cx = rawCx - padLeft;
        const float cy = rawCy - padTop;
        const float halfW = rawW * 0.5f;
        const float halfH = rawH * 0.5f;

        const float nx1 = std::clamp((cx - halfW) * invScaleW, 0.0f, 1.0f);
        const float ny1 = std::clamp((cy - halfH) * invScaleH, 0.0f, 1.0f);
        const float nx2 = std::clamp((cx + halfW) * invScaleW, 0.0f, 1.0f);
        const float ny2 = std::clamp((cy + halfH) * invScaleH, 0.0f, 1.0f);
        // Positive conjunction rejects NaN cleanly (H-P8).
        if (!(nx2 > nx1 && ny2 > ny1)) continue;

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
            if (candidates[j].cls != a.cls) continue;
            if (computeIoU(a, candidates[j]) > iouThreshold) {
                suppressed[j] = true;
            }
        }
    }

    const size_t maxBoxes = static_cast<size_t>(std::numeric_limits<jint>::max() / 6);
    const size_t safeCount = std::min(kept.size(), maxBoxes);
    const jsize flatLen = static_cast<jsize>(safeCount * 6);
    jfloatArray result = env->NewFloatArray(flatLen);
    if (!result) return nullptr;

    std::vector<float> flat;
    flat.reserve(static_cast<size_t>(flatLen));
    for (size_t i = 0; i < safeCount; ++i) {
        const RawBox& b = kept[i];
        flat.push_back(static_cast<float>(b.cls));
        flat.push_back(b.score);
        flat.push_back(b.x1);
        flat.push_back(b.y1);
        flat.push_back(b.x2);
        flat.push_back(b.y2);
    }
    env->SetFloatArrayRegion(result, 0, flatLen, flat.data());
    return result;
}
