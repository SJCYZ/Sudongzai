#include <dlfcn.h>
#include <jni.h>

#include <array>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

#include "litert/c/internal/litert_runtime_c_api.h"

namespace {

void check(LiteRtStatus status, const char* operation) {
    if (status != kLiteRtStatusOk) {
        throw std::runtime_error(std::string("LiteRT ") + operation + " failed (" +
                                 std::to_string(status) + ")");
    }
}

std::string getString(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* utf = env->GetStringUTFChars(value, nullptr);
    if (!utf) throw std::bad_alloc();
    std::string result(utf);
    env->ReleaseStringUTFChars(value, utf);
    return result;
}

void throwJava(JNIEnv* env, const std::exception& error) {
    if (!env->ExceptionCheck()) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
    }
}

class Session {
public:
    Session() {
        if (!library) throw std::runtime_error(dlerror());
        // The SDK and both Maven artifacts are pinned together. This is the table
        // used by LiteRT's own dynamic C++ wrapper to access its compiled model API.
        api = static_cast<const LiteRtRuntimeCApiStruct*>(dlsym(library.get(), "kLiteRtRuntimeBuiltin"));
        if (!api) throw std::runtime_error("LiteRT compiled model API unavailable");
    }

    ~Session() {
        if (output) api->litert_destroy_tensor_buffer(output);
        if (input) api->litert_destroy_tensor_buffer(input);
        if (compiled) api->litert_destroy_compiled_model(compiled);
        if (model) api->litert_destroy_model(model);
        if (options) api->litert_destroy_options(options);
        if (environment) api->litert_destroy_environment(environment);
    }

    std::array<jint, 3> open(const std::string& path, const std::string& libraryDir,
                             const std::string& cacheDir, bool npu, int channels) {
        std::vector<LiteRtEnvOption> settings;
        auto addDirectory = [&](LiteRtEnvOptionTag tag, const std::string& directory) {
            settings.push_back({tag, {kLiteRtAnyTypeString, {.str_value = directory.c_str()}}});
        };
        if (npu) {
            if (libraryDir.empty()) throw std::runtime_error("Missing MediaTek plugin directory");
            addDirectory(kLiteRtEnvOptionTagCompilerPluginLibraryDir, libraryDir);
            addDirectory(kLiteRtEnvOptionTagDispatchLibraryDir, libraryDir);
            if (!cacheDir.empty()) addDirectory(kLiteRtEnvOptionTagCompilerCacheDir, cacheDir);
        }
        check(api->litert_create_environment(static_cast<int>(settings.size()), settings.data(), &environment),
              "create environment");
        check(api->litert_create_model_from_file(environment, path.c_str(), &model), "load model");
        LiteRtSignature signature;
        check(api->litert_get_model_signature(model, 0, &signature), "get signature");
        LiteRtParamIndex inputCount, outputCount;
        check(api->litert_get_num_signature_inputs(signature, &inputCount), "count inputs");
        check(api->litert_get_num_signature_outputs(signature, &outputCount), "count outputs");
        if (inputCount != 1 || outputCount != 1) {
            throw std::runtime_error("LiteRT model must have exactly one input and one output");
        }
        LiteRtTensor image, detections;
        check(api->litert_get_signature_input_tensor_by_index(signature, 0, &image), "get input");
        check(api->litert_get_signature_output_tensor_by_index(signature, 0, &detections), "get output");
        LiteRtRankedTensorType in, out;
        check(api->litert_get_ranked_tensor_type(image, &in), "get input shape");
        check(api->litert_get_ranked_tensor_type(detections, &out), "get output shape");
        const auto& i = in.layout.dimensions;
        const auto& o = out.layout.dimensions;
        if (in.element_type != kLiteRtElementTypeFloat32 || in.layout.rank != 4 ||
            i[0] != 1 || i[3] != 3 || i[1] < 128 || i[1] > 1920 || i[2] < 128 || i[2] > 1920) {
            throw std::runtime_error("LiteRT expects static FP32 [1,H,W,3] input, H/W in 128..1920");
        }
        constexpr int maxAnchors = 240 * 240 + 120 * 120 + 60 * 60;
        if (out.element_type != kLiteRtElementTypeFloat32 || out.layout.rank != 3 ||
            o[0] != 1 || o[1] != channels || o[2] < 1 || o[2] > maxAnchors) {
            throw std::runtime_error("LiteRT expects static FP32 [1," + std::to_string(channels) + ",N] output");
        }
        inputCountFloats = i[1] * i[2] * 3;
        outputCountFloats = o[1] * o[2];
        check(api->litert_create_options(&options), "create options");
        const auto accelerator = npu ? kLiteRtHwAcceleratorNpu : kLiteRtHwAcceleratorCpu;
        check(api->litert_set_options_hardware_accelerators(options, accelerator), "select accelerator");
        check(api->litert_create_compiled_model(environment, model, options, &compiled), "compile model");
        if (npu) {
            bool fullyAccelerated = false;
            check(api->litert_compiled_model_is_non_cpu_fully_accelerated(compiled, &fullyAccelerated),
                  "verify NPU delegation");
            if (!fullyAccelerated) {
                throw std::runtime_error("MediaTek NPU did not delegate the complete graph");
            }
        }
        LiteRtTensorBufferRequirements inReq, outReq;
        check(api->litert_get_compiled_model_input_buffer_requirements(compiled, 0, 0, &inReq),
              "get input requirements");
        check(api->litert_get_compiled_model_output_buffer_requirements(compiled, 0, 0, &outReq),
              "get output requirements");
        allocate(in, inReq, inputCountFloats, &input);
        allocate(out, outReq, outputCountFloats, &output);
        return {i[2], i[1], o[2]};
    }

    void run(JNIEnv* env, jobject inputBuffer, jobject outputBuffer) {
        auto in = env->GetDirectBufferAddress(inputBuffer);
        auto out = env->GetDirectBufferAddress(outputBuffer);
        if (!in || !out || env->GetDirectBufferCapacity(inputBuffer) != inputCountFloats ||
            env->GetDirectBufferCapacity(outputBuffer) != outputCountFloats) {
            throw std::runtime_error("Invalid LiteRT direct FloatBuffer capacity");
        }
        void* mapped;
        check(api->litert_lock_tensor_buffer(input, &mapped, kLiteRtTensorBufferLockModeWrite), "lock input");
        std::memcpy(mapped, in, inputCountFloats * sizeof(float));
        check(api->litert_unlock_tensor_buffer(input), "unlock input");
        check(api->litert_run_compiled_model(compiled, 0, 1, &input, 1, &output), "run model");
        check(api->litert_lock_tensor_buffer(output, &mapped, kLiteRtTensorBufferLockModeRead), "lock output");
        std::memcpy(out, mapped, outputCountFloats * sizeof(float));
        check(api->litert_unlock_tensor_buffer(output), "unlock output");
    }

private:
    void allocate(const LiteRtRankedTensorType& type, LiteRtTensorBufferRequirements requirements,
                  int elements, LiteRtTensorBuffer* buffer) {
        check(api->litert_create_managed_tensor_buffer_from_requirements(environment, &type, requirements, buffer),
              "allocate tensor buffer");
        size_t packed;
        check(api->litert_get_tensor_buffer_packed_size(*buffer, &packed), "get packed buffer size");
        if (packed != elements * sizeof(float)) throw std::runtime_error("Unexpected LiteRT tensor buffer size");
    }

    std::unique_ptr<void, decltype(&dlclose)> library{dlopen("libLiteRt.so", RTLD_NOW | RTLD_LOCAL), dlclose};
    const LiteRtRuntimeCApiStruct* api = nullptr;
    LiteRtEnvironment environment = nullptr;
    LiteRtOptions options = nullptr;
    LiteRtModel model = nullptr;
    LiteRtCompiledModel compiled = nullptr;
    LiteRtTensorBuffer input = nullptr, output = nullptr;
    int inputCountFloats = 0, outputCountFloats = 0;
};

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_endfield_combatassist_vision_LiteRtYoloSession_nativeOpen(
    JNIEnv* env, jclass, jstring path, jstring libraryDir, jstring cacheDir,
    jboolean npu, jint channels, jintArray dimensions) {
    try {
        auto session = std::make_unique<Session>();
        auto shape = session->open(getString(env, path), getString(env, libraryDir), getString(env, cacheDir), npu, channels);
        env->SetIntArrayRegion(dimensions, 0, shape.size(), shape.data());
        if (env->ExceptionCheck()) return 0;
        return reinterpret_cast<jlong>(session.release());
    } catch (const std::exception& e) {
        throwJava(env, e);
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_endfield_combatassist_vision_LiteRtYoloSession_nativeRun(
    JNIEnv* env, jclass, jlong handle, jobject input, jobject output) {
    try {
        reinterpret_cast<Session*>(handle)->run(env, input, output);
    } catch (const std::exception& e) {
        throwJava(env, e);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_endfield_combatassist_vision_LiteRtYoloSession_nativeClose(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<Session*>(handle);
}
