#include "lyricalign/neri_lyricalign_pron.h"
#include "lyricalign/neri_lyricalign_session.h"
#include "lyricalign/neri_lyricalign_song.h"

#include <jni.h>

#include <climits>
#include <new>
#include <string>
#include <vector>

namespace {

using neri::lyricalign::FrameScores;
using neri::lyricalign::Language;
using neri::lyricalign::Lyrics;
using neri::lyricalign::PronunciationTable;
using neri::lyricalign::SongSession;

/** 与 Kotlin 侧的同名常量一致 */
constexpr jint kNoOffset = INT_MIN;
constexpr jint kFailed = INT_MAX;
static_assert(neri::lyricalign::kWaitForAudio == -1 && neri::lyricalign::kHeardEverything == -2);

struct Session {
    explicit Session(int sourceRate) : song(sourceRate) {}

    SongSession song;
    /** 只在送声音的线程上用 */
    std::vector<float> block;
};

Session* sessionFrom(jlong handle) {
    return reinterpret_cast<Session*>(handle);
}

std::vector<int> copyInts(JNIEnv* env, jintArray source) {
    if (source == nullptr) {
        return {};
    }
    std::vector<int> values(env->GetArrayLength(source));
    env->GetIntArrayRegion(source, 0, static_cast<jsize>(values.size()), values.data());
    return values;
}

std::vector<uint8_t> copyFlags(JNIEnv* env, jbooleanArray source) {
    if (source == nullptr) {
        return {};
    }
    std::vector<uint8_t> values(env->GetArrayLength(source));
    env->GetBooleanArrayRegion(source, 0, static_cast<jsize>(values.size()), values.data());
    return values;
}

// 缓冲由 Java 侧以 float 视图传入，容量按 float 个数计
float* floatAddress(JNIEnv* env, jobject buffer, jlong needed) {
    if (buffer == nullptr || env->GetDirectBufferCapacity(buffer) < needed) {
        return nullptr;
    }
    return static_cast<float*>(env->GetDirectBufferAddress(buffer));
}

} // namespace

extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativeOpenPronunciation(
    JNIEnv* env,
    jclass /*clazz*/,
    jobject data
) {
    const auto* address = static_cast<const uint8_t*>(env->GetDirectBufferAddress(data));
    const jlong size = env->GetDirectBufferCapacity(data);
    if (address == nullptr || size <= 0) {
        return 0;
    }
    try {
        auto* table = new PronunciationTable(address, static_cast<std::size_t>(size));
        if (!table->valid()) {
            delete table;
            return 0;
        }
        return reinterpret_cast<jlong>(table);
    } catch (const std::bad_alloc&) {
        return 0;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativeClosePronunciation(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    delete reinterpret_cast<PronunciationTable*>(handle);
}

extern "C"
JNIEXPORT jintArray JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativePronounce(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jstring text,
    jintArray unitEnds,
    jint language
) {
    const auto* table = reinterpret_cast<const PronunciationTable*>(handle);
    if (table == nullptr || text == nullptr) {
        return nullptr;
    }
    try {
        std::u16string characters(env->GetStringLength(text), u'\0');
        env->GetStringRegion(
            text, 0, static_cast<jsize>(characters.size()), reinterpret_cast<jchar*>(characters.data())
        );
        std::vector<jint> flat;
        for (const auto& unit : table->read(characters, copyInts(env, unitEnds), static_cast<Language>(language))) {
            flat.push_back(static_cast<jint>(unit.size()));
            flat.insert(flat.end(), unit.begin(), unit.end());
        }
        jintArray result = env->NewIntArray(static_cast<jsize>(flat.size()));
        if (result != nullptr) {
            env->SetIntArrayRegion(result, 0, static_cast<jsize>(flat.size()), flat.data());
        }
        return result;
    } catch (const std::bad_alloc&) {
        return nullptr;
    }
}

extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativeCreateSong(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jint sampleRate
) {
    try {
        auto* session = new Session(sampleRate);
        if (!session->song.valid()) {
            delete session;
            return 0;
        }
        return reinterpret_cast<jlong>(session);
    } catch (const std::bad_alloc&) {
        return 0;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativeReleaseSong(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    delete sessionFrom(handle);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativePushAudio(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jfloatArray mono,
    jint count
) {
    Session* session = sessionFrom(handle);
    if (session == nullptr || mono == nullptr || count < 0 || count > env->GetArrayLength(mono)) {
        return JNI_FALSE;
    }
    try {
        session->block.resize(count);
        env->GetFloatArrayRegion(mono, 0, count, session->block.data());
        session->song.push(session->block.data(), count);
        return JNI_TRUE;
    } catch (const std::bad_alloc&) {
        return JNI_FALSE;
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativeListenEarly(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle,
    jint listeners
) {
    Session* session = sessionFrom(handle);
    try {
        return session != nullptr && session->song.listenEarly(listeners) ? JNI_TRUE : JNI_FALSE;
    } catch (const std::bad_alloc&) {
        return JNI_FALSE;
    }
}

extern "C"
JNIEXPORT jint JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativeNextWindow(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle,
    jint listener
) {
    Session* session = sessionFrom(handle);
    return session == nullptr ? neri::lyricalign::kHeardEverything : session->song.nextWindow(listener);
}

extern "C"
JNIEXPORT jint JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativeFinishAudio(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle,
    jint listeners
) {
    Session* session = sessionFrom(handle);
    try {
        return session == nullptr ? 0 : session->song.finishAudio(listeners);
    } catch (const std::bad_alloc&) {
        return 0;
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativeReadWindow(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jint index,
    jobject target
) {
    Session* session = sessionFrom(handle);
    float* out = floatAddress(env, target, neri::lyricalign::kMelBands * neri::lyricalign::kWindowMelFrames);
    try {
        return session != nullptr && out != nullptr && session->song.readWindow(index, out) ? JNI_TRUE : JNI_FALSE;
    } catch (const std::bad_alloc&) {
        return JNI_FALSE;
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativeStoreScores(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jint listener,
    jint index,
    jobject scores,
    jint symbols,
    jboolean voiced
) {
    Session* session = sessionFrom(handle);
    if (session == nullptr || symbols <= 0) {
        return JNI_FALSE;
    }
    const jlong needed = static_cast<jlong>(neri::lyricalign::kWindowScoreFrames) * (symbols + (voiced ? 1 : 0));
    const float* values = floatAddress(env, scores, needed);
    try {
        const bool stored = values != nullptr && session->song.storeScores(listener, index, values, symbols, voiced != JNI_FALSE);
        return stored ? JNI_TRUE : JNI_FALSE;
    } catch (const std::bad_alloc&) {
        return JNI_FALSE;
    }
}

/**
 * times 前一半写每个字的开始时间，后一半写结束时间，单位毫秒
 * 返回歌词自带时间的整体偏移；没有自带时间或看不出规律时返回 kNoOffset，无法对齐时返回 kFailed
 */
extern "C"
JNIEXPORT jint JNICALL
Java_moe_ouom_neriplayer_core_player_lyrics_align_engine_LyricAlignNativeBridge_nativeAlign(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jintArray symbols,
    jintArray unitEnds,
    jintArray lineEnds,
    jbooleanArray asides,
    jintArray lineStartMs,
    jintArray times,
    jfloatArray confidence,
    jbooleanArray trusted
) {
    const Session* session = sessionFrom(handle);
    if (session == nullptr || !session->song.ready()) {
        return kFailed;
    }
    try {
        const SongSession& song = session->song;
        const FrameScores scores = song.scores(0);
        const Lyrics lyrics{
            copyInts(env, symbols),
            copyInts(env, unitEnds),
            copyInts(env, lineEnds),
            copyFlags(env, asides)
        };
        const bool fits = lyrics.valid(scores.symbols) && env->GetArrayLength(times) >= 2 * lyrics.units() &&
            env->GetArrayLength(confidence) >= lyrics.lines() && env->GetArrayLength(trusted) >= lyrics.lines();
        if (!fits) {
            return kFailed;
        }
        const std::vector<int> starts = copyInts(env, lineStartMs);
        const auto timing = song.listeners() > 1 ?
            neri::lyricalign::timeSongTwice(scores, song.scores(1), lyrics, starts) :
            neri::lyricalign::timeSong(scores, lyrics, starts);
        env->SetIntArrayRegion(times, 0, lyrics.units(), timing.startMs.data());
        env->SetIntArrayRegion(times, lyrics.units(), lyrics.units(), timing.endMs.data());
        env->SetFloatArrayRegion(confidence, 0, lyrics.lines(), timing.confidence.data());
        env->SetBooleanArrayRegion(trusted, 0, lyrics.lines(), timing.trusted.data());
        return timing.offsetMs.value_or(kNoOffset);
    } catch (const std::bad_alloc&) {
        return kFailed;
    }
}
