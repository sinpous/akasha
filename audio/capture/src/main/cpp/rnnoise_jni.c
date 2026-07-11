#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>

#include "rnnoise.h"
#include "speex/speex_resampler.h"

#define INPUT_SAMPLES 320
#define RNNOISE_SAMPLES 960
#define RNNOISE_FRAME_SAMPLES 480
#define PCM_BYTES (INPUT_SAMPLES * 2)

typedef struct {
    DenoiseState *denoiser;
    SpeexResamplerState *upsampler;
    SpeexResamplerState *downsampler;
    int16_t input[INPUT_SAMPLES];
    int16_t upsampled[RNNOISE_SAMPLES];
    int16_t denoised[RNNOISE_SAMPLES];
    int16_t output[INPUT_SAMPLES];
    float rnnoise_input[RNNOISE_SAMPLES];
    float rnnoise_output[RNNOISE_SAMPLES];
} AkashaRnnoiseState;

static void destroy_state(AkashaRnnoiseState *state) {
    if (state == NULL) return;
    if (state->denoiser != NULL) rnnoise_destroy(state->denoiser);
    if (state->upsampler != NULL) speex_resampler_destroy(state->upsampler);
    if (state->downsampler != NULL) speex_resampler_destroy(state->downsampler);
    free(state);
}

static int16_t clamp_pcm16(float value) {
    if (value >= 32767.0f) return INT16_MAX;
    if (value <= -32768.0f) return INT16_MIN;
    return (int16_t)lrintf(value);
}

JNIEXPORT jlong JNICALL
Java_dev_akasha_audio_capture_RnnoiseNativeBridge_nativeCreate(JNIEnv *env, jobject receiver) {
    (void)env;
    (void)receiver;
    if (rnnoise_get_frame_size() != RNNOISE_FRAME_SAMPLES) return 0;

    AkashaRnnoiseState *state = (AkashaRnnoiseState *)calloc(1, sizeof(AkashaRnnoiseState));
    if (state == NULL) return 0;

    int error = RESAMPLER_ERR_SUCCESS;
    state->denoiser = rnnoise_create(NULL);
    state->upsampler = speex_resampler_init(
        1, 16000, 48000, SPEEX_RESAMPLER_QUALITY_VOIP, &error);
    if (error != RESAMPLER_ERR_SUCCESS) {
        destroy_state(state);
        return 0;
    }
    state->downsampler = speex_resampler_init(
        1, 48000, 16000, SPEEX_RESAMPLER_QUALITY_VOIP, &error);
    if (state->denoiser == NULL || state->upsampler == NULL ||
        state->downsampler == NULL || error != RESAMPLER_ERR_SUCCESS) {
        destroy_state(state);
        return 0;
    }
    return (jlong)(uintptr_t)state;
}

JNIEXPORT jfloat JNICALL
Java_dev_akasha_audio_capture_RnnoiseNativeBridge_nativeProcess(
    JNIEnv *env,
    jobject receiver,
    jlong handle,
    jbyteArray input,
    jbyteArray output) {
    (void)receiver;
    AkashaRnnoiseState *state = (AkashaRnnoiseState *)(uintptr_t)handle;
    if (state == NULL || input == NULL || output == NULL) return -1.0f;
    if ((*env)->GetArrayLength(env, input) != PCM_BYTES ||
        (*env)->GetArrayLength(env, output) != PCM_BYTES) return -2.0f;

    jbyte input_bytes[PCM_BYTES];
    jbyte output_bytes[PCM_BYTES];
    (*env)->GetByteArrayRegion(env, input, 0, PCM_BYTES, input_bytes);
    if ((*env)->ExceptionCheck(env)) return -3.0f;

    for (int i = 0; i < INPUT_SAMPLES; ++i) {
        uint16_t low = (uint8_t)input_bytes[i * 2];
        uint16_t high = (uint8_t)input_bytes[i * 2 + 1];
        state->input[i] = (int16_t)(low | (uint16_t)(high << 8));
    }

    spx_uint32_t up_input_length = INPUT_SAMPLES;
    spx_uint32_t up_output_length = RNNOISE_SAMPLES;
    int error = speex_resampler_process_int(
        state->upsampler,
        0,
        state->input,
        &up_input_length,
        state->upsampled,
        &up_output_length);
    if (error != RESAMPLER_ERR_SUCCESS || up_input_length != INPUT_SAMPLES ||
        up_output_length != RNNOISE_SAMPLES) return -4.0f;

    for (int i = 0; i < RNNOISE_SAMPLES; ++i) {
        state->rnnoise_input[i] = (float)state->upsampled[i];
    }

    float voice_probability = 0.0f;
    for (int frame = 0; frame < 2; ++frame) {
        int offset = frame * RNNOISE_FRAME_SAMPLES;
        float probability = rnnoise_process_frame(
            state->denoiser,
            state->rnnoise_output + offset,
            state->rnnoise_input + offset);
        if (!isfinite(probability)) return -5.0f;
        voice_probability += probability;
    }

    for (int i = 0; i < RNNOISE_SAMPLES; ++i) {
        if (!isfinite(state->rnnoise_output[i])) return -5.0f;
        state->denoised[i] = clamp_pcm16(state->rnnoise_output[i]);
    }

    spx_uint32_t down_input_length = RNNOISE_SAMPLES;
    spx_uint32_t down_output_length = INPUT_SAMPLES;
    error = speex_resampler_process_int(
        state->downsampler,
        0,
        state->denoised,
        &down_input_length,
        state->output,
        &down_output_length);
    if (error != RESAMPLER_ERR_SUCCESS || down_input_length != RNNOISE_SAMPLES ||
        down_output_length != INPUT_SAMPLES) return -6.0f;

    for (int i = 0; i < INPUT_SAMPLES; ++i) {
        uint16_t sample = (uint16_t)state->output[i];
        output_bytes[i * 2] = (jbyte)(sample & 0xffu);
        output_bytes[i * 2 + 1] = (jbyte)((sample >> 8) & 0xffu);
    }
    (*env)->SetByteArrayRegion(env, output, 0, PCM_BYTES, output_bytes);
    if ((*env)->ExceptionCheck(env)) return -7.0f;
    return voice_probability * 0.5f;
}

JNIEXPORT void JNICALL
Java_dev_akasha_audio_capture_RnnoiseNativeBridge_nativeDestroy(
    JNIEnv *env,
    jobject receiver,
    jlong handle) {
    (void)env;
    (void)receiver;
    destroy_state((AkashaRnnoiseState *)(uintptr_t)handle);
}
