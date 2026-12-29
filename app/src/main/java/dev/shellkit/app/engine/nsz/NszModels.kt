package dev.shellkit.app.engine.nsz

enum class NszContainerType(val extension: String, val label: String) {
    NSP("nsp", "NSP"),
    NSZ("nsz", "NSZ"),
    XCI("xci", "XCI"),
    XCZ("xcz", "XCZ"),
    UNKNOWN("", "Unknown");

    val isCompressed: Boolean
        get() = this == NSZ || this == XCZ

    val targetFormat: NszContainerType
        get() = when (this) {
            NSP -> NSZ
            NSZ -> NSP
            XCI -> XCZ
            XCZ -> XCI
            UNKNOWN -> UNKNOWN
        }
}

enum class NszCompressionMode(val label: String, val subtitle: String) {
    SOLID("Solid (Smallest)", "Best compression ratio · works with all installers"),
    BLOCK("Block (Random-Access)", "1 MiB independent blocks · streamable in emulators"),
}

enum class NszOperation(val label: String) {
    COMPRESS("Compress"),
    DECOMPRESS("Decompress"),
}

data class NszOptions(
    val mode: NszCompressionMode = NszCompressionMode.SOLID,
    val zstdLevel: Int = 3,
    val blockSizeExponent: Int = 20, // 1 MiB blocks for NCZBLOCK
    val verifyOutput: Boolean = true,
) {
    val clampedLevel: Int get() = zstdLevel.coerceIn(1, 22)
    val clampedBlockExponent: Int get() = blockSizeExponent.coerceIn(14, 24)
    val blockSizeBytes: Int get() = 1 shl clampedBlockExponent
}

data class NszProgress(
    val phase: String,
    val currentEntry: String = "",
    val entryIndex: Int = 0,
    val entryCount: Int = 0,
    val bytesProcessed: Long = 0L,
    val totalBytes: Long = 0L,
    val outputBytesWritten: Long = 0L,
    val speedBytesPerSec: Long = 0L,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesProcessed.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
}

data class NszResult(
    val success: Boolean,
    val operation: NszOperation,
    val inputFormat: NszContainerType,
    val outputFormat: NszContainerType,
    val outputPath: String? = null,
    val outputUri: String? = null,
    val inputBytes: Long = 0L,
    val outputBytes: Long = 0L,
    val compressedNcaCount: Int = 0,
    val passthroughEntryCount: Int = 0,
    val verifiedNcaCount: Int = 0,
    val elapsedMs: Long = 0L,
    val message: String = "",
    val error: String? = null,
) {
    val savedBytes: Long get() = inputBytes - outputBytes
    val savedPercent: Float
        get() = if (inputBytes > 0L) ((inputBytes - outputBytes).toDouble() / inputBytes.toDouble() * 100.0).toFloat() else 0f
}

internal data class NczSection(
    val offset: Long,
    val size: Long,
    val cryptoType: Long, // 1 = raw/none, 3 = AES-128-CTR
    val cryptoKey: ByteArray, // 16 bytes
    val cryptoCounter: ByteArray, // 16 bytes (first 8 bytes = big-endian upper CTR, last 8 = 0)
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NczSection) return false
        return offset == other.offset &&
            size == other.size &&
            cryptoType == other.cryptoType &&
            cryptoKey.contentEquals(other.cryptoKey) &&
            cryptoCounter.contentEquals(other.cryptoCounter)
    }

    override fun hashCode(): Int {
        var r = offset.hashCode()
        r = 31 * r + size.hashCode()
        r = 31 * r + cryptoType.hashCode()
        r = 31 * r + cryptoKey.contentHashCode()
        r = 31 * r + cryptoCounter.contentHashCode()
        return r
    }
}

internal data class NczBlockHeader(
    val version: Int,
    val type: Int,
    val unused: Int,
    val blockSizeExponent: Int,
    val numberOfBlocks: Int,
    val decompressedSize: Long,
    val compressedBlockSizes: IntArray,
) {
    val blockSize: Int get() = 1 shl blockSizeExponent
}
