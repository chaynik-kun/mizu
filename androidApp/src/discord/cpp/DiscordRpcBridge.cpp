#include <jni.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <optional>
#include <string>
#include <utility>

#define DISCORDPP_IMPLEMENTATION
#include "discordpp.h"

namespace {
constexpr jint pending = 0;
constexpr jint accepted = 1;
constexpr jint unavailable = 2;
constexpr jint failed = 3;

struct Session {
    discordpp::Client client;
    std::shared_ptr<std::atomic<jint>> result;
};

Session& session(jlong handle) {
    return *reinterpret_cast<Session*>(static_cast<intptr_t>(handle));
}

std::optional<std::string> text(JNIEnv* env, jbyteArray bytes) {
    if (bytes == nullptr) return std::nullopt;
    std::string value(static_cast<size_t>(env->GetArrayLength(bytes)), '\0');
    if (value.empty()) return std::nullopt;
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(value.size()), reinterpret_cast<jbyte*>(value.data()));
    if (env->ExceptionCheck()) return std::nullopt;
    if (value.size() > 128) {
        size_t end = 128;
        while ((static_cast<unsigned char>(value[end]) & 0xc0) == 0x80) --end;
        value.resize(end);
    }
    if (value.size() < 2) return std::nullopt;
    return value;
}

jint publishResult(const discordpp::ClientResult& result) {
    if (result.Successful()) return accepted;
    switch (result.Type()) {
        case discordpp::ErrorType::NetworkError:
        case discordpp::ErrorType::ClientNotReady:
        case discordpp::ErrorType::Disabled:
        case discordpp::ErrorType::ClientDestroyed:
            return unavailable;
        default:
            return failed;
    }
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_chaynik_mizu_androidApp_discord_DiscordRpcNative_open(JNIEnv*, jobject, jlong applicationId) {
    try {
        const auto major = discordpp::Client::GetVersionMajor();
        if (applicationId == 0 || major < 1 || (major == 1 && discordpp::Client::GetVersionMinor() < 10)) return 0;
        auto connection = std::make_unique<Session>();
        connection->client.SetApplicationId(static_cast<uint64_t>(applicationId));
        return static_cast<jlong>(reinterpret_cast<intptr_t>(connection.release()));
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_chaynik_mizu_androidApp_discord_DiscordRpcNative_send(
    JNIEnv* env, jobject, jlong handle, jbyteArray details, jbyteArray state, jlong start, jlong end
) {
    try {
        auto& connection = session(handle);
        discordpp::Activity activity;
        activity.SetType(discordpp::ActivityTypes::Listening);
        activity.SetDetails(text(env, details));
        if (env->ExceptionCheck()) return JNI_FALSE;
        activity.SetState(text(env, state));
        if (env->ExceptionCheck()) return JNI_FALSE;
        if (start >= 0) {
            discordpp::ActivityTimestamps timestamps;
            timestamps.SetStart(static_cast<uint64_t>(start));
            if (end >= start) timestamps.SetEnd(static_cast<uint64_t>(end));
            activity.SetTimestamps(std::move(timestamps));
        }
        auto result = std::make_shared<std::atomic<jint>>(pending);
        connection.result = result;
        connection.client.UpdateRichPresence(std::move(activity), [weak = std::weak_ptr(result)](const auto& response) {
            if (auto slot = weak.lock()) slot->store(publishResult(response));
        });
        return JNI_TRUE;
    } catch (...) {
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_chaynik_mizu_androidApp_discord_DiscordRpcNative_poll(JNIEnv*, jobject, jlong handle) {
    try {
        discordpp::RunCallbacks();
        const auto& result = session(handle).result;
        return result ? result->exchange(pending) : pending;
    } catch (...) {
        return failed;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_chaynik_mizu_androidApp_discord_DiscordRpcNative_clear(JNIEnv*, jobject, jlong handle) {
    try {
        auto& connection = session(handle);
        connection.result.reset();
        connection.client.ClearRichPresence();
    } catch (...) {
    }
}

extern "C" JNIEXPORT void JNICALL
Java_chaynik_mizu_androidApp_discord_DiscordRpcNative_close(JNIEnv*, jobject, jlong handle) {
    delete &session(handle);
}
