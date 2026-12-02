package com.danyfy.engine.android

import androidx.annotation.Keep
import java.io.File

/**
 * Native Rust bridge for `:engine-android` (`libdanyfy_rust.so`):
 * - Boosts the `Media3DrmPlayer` playback looper thread to `ANDROID_PRIORITY_URGENT_AUDIO` (-19)
 * - Extracts the Widevine `pssh` box from MP4 init chunks in native Rust
 */
@Keep
internal object DanyFyRustBridge {
    val available: Boolean = runCatching {
        try {
            System.loadLibrary("danyfy_rust")
            true
        } catch (_: UnsatisfiedLinkError) {
            val cwd = File(System.getProperty("user.dir") ?: ".").absoluteFile
            val candidates = buildList {
                add(File("../rust-audio/target/release/libdanyfy_rust.so"))
                add(File("rust-audio/target/release/libdanyfy_rust.so"))
                add(File("base/rust-audio/target/release/libdanyfy_rust.so"))
                generateSequence(cwd) { it.parentFile }.take(5).forEach { dir ->
                    add(File(dir, "rust-audio/target/release/libdanyfy_rust.so"))
                    add(File(dir, "base/rust-audio/target/release/libdanyfy_rust.so"))
                }
            }
            val hostSo = candidates.firstOrNull { it.isFile }
            if (hostSo != null) {
                try {
                    System.load(hostSo.absolutePath)
                } catch (_: UnsatisfiedLinkError) {
                    val copy = File.createTempFile("danyfy_rust_", ".so").apply { deleteOnExit() }
                    hostSo.copyTo(copy, overwrite = true)
                    System.load(copy.absolutePath)
                }
                true
            } else {
                false
            }
        }
    }.getOrDefault(false)

    fun boostAudioThread(): Int = if (available) runCatching { nativeBoostAudioThread() }.getOrDefault(-1) else -1

    fun extractWidevinePssh(initBytes: ByteArray): ByteArray? =
        if (available) runCatching { nativeExtractWidevinePssh(initBytes) }.getOrNull() else null

    @JvmStatic external fun nativeBoostAudioThread(): Int
    @JvmStatic external fun nativeExtractWidevinePssh(initBytes: ByteArray): ByteArray?
}
