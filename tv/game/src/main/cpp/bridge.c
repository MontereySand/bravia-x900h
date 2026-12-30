#include <jni.h>
#include <android/bitmap.h>
#include <string.h>
#include "libretro.h"

// One foreground worker owns the non-reentrant core. No frontend paths or services.
#define JNI(name) Java_dev_tvworkbench_game_Core_##name
static bool loaded, valid;
static int model, buttons;
static AndroidBitmapInfo image;
static void *pixels;
static int16_t *pcm;
static size_t written, capacity;
static int step, phase, left, right;

static bool environment(unsigned cmd, void *data) {
    switch (cmd) {
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
        return *(enum retro_pixel_format *)data == RETRO_PIXEL_FORMAT_RGB565;
    case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:
        return true;
    case RETRO_ENVIRONMENT_GET_VARIABLE: {
        struct retro_variable *v = data;
        if (!strcmp(v->key, "mgba_gb_model")) v->value = model == 1 ? "Game Boy Color" : "Game Boy";
        else if (!strcmp(v->key, "mgba_use_bios") || !strcmp(v->key, "mgba_sgb_borders")) v->value = "OFF";
        else if (!strcmp(v->key, "mgba_gb_colors")) v->value = "Grayscale";
        else if (!strcmp(v->key, "mgba_gb_colors_preset")) v->value = "0";
        else return false;
        return true;
    }
    default: return false;
    }
}

static void poll(void) {}
static int16_t input(unsigned port, unsigned device, unsigned index, unsigned id) {
    if (port || index || device != RETRO_DEVICE_JOYPAD) return 0;
    return id == RETRO_DEVICE_ID_JOYPAD_MASK ? buttons : id < 16 && (buttons & (1 << id));
}

static void video(const void *src, unsigned w, unsigned h, size_t pitch) {
    if (!src || w != image.width || h != image.height || pitch < w * 2) return;
    valid = true;
    if (!pixels) return;
    for (unsigned y = 0; y < h; y++)
        memcpy((char *)pixels + y * image.stride, (const char *)src + y * pitch, w * 2);
}

// The pinned port produces 131072 Hz (GB) or 65536 Hz (GBA). Average adjacent
// samples down to 32768 Hz before AudioTrack's device-rate conversion.
static size_t audio(const int16_t *src, size_t frames) {
    if (!pcm) return 0;
    for (size_t i = 0; i < frames; i++) {
        left += *src++;
        right += *src++;
        if (++phase == step) {
            if (written + 2 <= capacity) {
                pcm[written] = left / step;
                pcm[written + 1] = right / step;
            }
            written += 2;
            phase = left = right = 0;
        }
    }
    return frames;
}

static void close_game(void) {
    if (loaded) {
        retro_unload_game();
        retro_deinit();
        loaded = false;
    }
}

JNIEXPORT jdouble JNICALL JNI(open)(JNIEnv *env, jobject self, jobject rom, jint system,
                                     jbyteArray ram, jbyteArray clock) {
    if (loaded || retro_api_version() != RETRO_API_VERSION) return 0;
    const jlong size = (*env)->GetDirectBufferCapacity(env, rom);
    const jsize r = ram ? (*env)->GetArrayLength(env, ram) : 0;
    const jsize c = clock ? (*env)->GetArrayLength(env, clock) : 0;
    if (size < 512 || size > 33554432 || r > 131072 || c > 128 || r + c > 131072) return 0;
    model = system;
    phase = left = right = 0;
    retro_set_environment(environment);
    retro_set_video_refresh(video);
    retro_set_audio_sample_batch(audio);
    retro_set_input_poll(poll);
    retro_set_input_state(input);
    retro_init();
    struct retro_game_info game = { .data = (*env)->GetDirectBufferAddress(env, rom), .size = size };
    if (!game.data || !retro_load_game(&game)) {
        retro_deinit();
        return 0;
    }
    loaded = true;
    // mGBA defers setup until run/serialize. RAM followed by RTC occupies the
    // same 128 KiB allocation even before cartridge save-type detection.
    jbyte *save = retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    if (r) (*env)->GetByteArrayRegion(env, ram, 0, r, save);
    if (c) (*env)->GetByteArrayRegion(env, clock, 0, c, save + r);
    struct retro_system_av_info av = {0};
    retro_get_system_av_info(&av);
    step = (int)av.timing.sample_rate / 32768;
    if ((step != 2 && step != 4) || !(av.timing.fps > 59 && av.timing.fps < 60)) {
        close_game();
        return 0;
    }
    return av.timing.fps;
}

JNIEXPORT jboolean JNICALL JNI(restore)(JNIEnv *env, jobject self, jbyteArray bytes) {
    jsize size = (*env)->GetArrayLength(env, bytes);
    if (!loaded || size <= 0 || size > 2097152) return false;
    jbyte *data = (*env)->GetByteArrayElements(env, bytes, NULL);
    if (!data) return false;
    bool ok = retro_unserialize(data, size);
    (*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
    return ok;
}

JNIEXPORT jint JNICALL JNI(frame)(JNIEnv *env, jobject self, jint keys, jobject bitmap, jobject samples) {
    if (!loaded) return -1;
    if (bitmap) {
        if (AndroidBitmap_getInfo(env, bitmap, &image) || image.format != ANDROID_BITMAP_FORMAT_RGB_565 ||
            AndroidBitmap_lockPixels(env, bitmap, &pixels)) return -1;
    } else {
        // The first fast-forward frame still needs a valid video callback.
        image.width = model == 2 ? 240 : 160;
        image.height = model == 2 ? 160 : 144;
    }
    pcm = (*env)->GetDirectBufferAddress(env, samples);
    capacity = (*env)->GetDirectBufferCapacity(env, samples) / 2;
    buttons = keys;
    written = 0;
    valid = false;
    if (pcm) retro_run();
    pcm = pixels = NULL;
    if (bitmap) AndroidBitmap_unlockPixels(env, bitmap);
    return valid && written <= capacity ? (jint)(written * 2) : -1;
}

JNIEXPORT jbyteArray JNICALL JNI(read)(JNIEnv *env, jobject self, jint kind) {
    if (!loaded || kind < 0 || kind > 2) return NULL;
    if (kind != 2) {
        unsigned id = kind == 0 ? RETRO_MEMORY_SAVE_RAM : RETRO_MEMORY_RTC;
        size_t size = retro_get_memory_size(id);
        if (size > (kind == 0 ? 131072 : 128)) return NULL;
        if (kind == 1 && retro_get_memory_size(RETRO_MEMORY_SAVE_RAM) > 131072 - size) return NULL;
        jbyteArray out = (*env)->NewByteArray(env, size);
        if (out && size) (*env)->SetByteArrayRegion(env, out, 0, size, retro_get_memory_data(id));
        return out;
    }
    size_t size = retro_serialize_size();
    if (!size || size > 2097152) return NULL;
    jbyteArray out = (*env)->NewByteArray(env, size);
    if (!out) return NULL;
    jbyte *data = (*env)->GetByteArrayElements(env, out, NULL);
    if (!data) return NULL;
    bool ok = retro_serialize(data, size);
    (*env)->ReleaseByteArrayElements(env, out, data, 0);
    return ok ? out : NULL;
}

JNIEXPORT void JNICALL JNI(close)(JNIEnv *env, jobject self) { close_game(); }
