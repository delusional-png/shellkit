package dev.shellkit.app.engine

object NativeBridge {
    val isNativeLoaded: Boolean = runCatching {
        System.loadLibrary("shellkit_core")
        true
    }.getOrDefault(false)

    val backendLabel: String
        get() = if (isNativeLoaded) {
            runCatching { "native-rust (${nativeVersion()})" }.getOrDefault("native-rust")
        } else {
            "jvm-streaming"
        }

    @JvmStatic
    external fun nativeVersion(): String

    @JvmStatic
    external fun nativeVerifyPfs0Magic(header: ByteArray): Boolean
}
