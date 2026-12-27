# Keep source filenames and line numbers so crash logs remain readable
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Chaquopy Python runtime & Java/Kotlin bridge
-keep class com.chaquo.python.** { *; }
-dontwarn com.chaquo.python.**

# Keep all engine classes, JNI externals (NativeBridge), and objects/callbacks passed into Python
# (RomfsSession, ShaderSplitProgressListener, SwitchContainerReader, PythonBridge, etc.)
-keep class dev.shellkit.app.engine.** { *; }

# Keep data models & reporters intact for clean diagnostics and JSON/TOML handling
-keep class dev.shellkit.app.data.** { *; }
-keep class * implements dev.shellkit.app.engine.ShaderSplitProgressListener { *; }

# Keep zstd-jni classes intact (native JNI lookup requires exact class/method names)
-keep class com.github.luben.zstd.** { *; }
-dontwarn com.github.luben.zstd.**
