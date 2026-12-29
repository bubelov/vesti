package org.vestifeed.ui.diagnostics

import coil3.ImageLoader

/**
 * Usage of a disk-backed cache. [path] is null only when a host has no
 * filesystem cache; [maxBytes] is null when the app does not cap the cache.
 * [fileCount] is reported where the host owns the directory and can count its
 * files (the audio cache); Coil does not expose a disk-entry count.
 */
data class DiskCacheStats(
    val path: String? = null,
    val usedBytes: Long = 0L,
    val maxBytes: Long? = null,
    val fileCount: Long? = null,
)

/** Usage of Coil's in-process memory cache. */
data class MemoryCacheStats(
    val entries: Long,
    val usedBytes: Long,
    val maxBytes: Long,
)

/** The cache snapshot the diagnostics screen renders. */
data class ImageCacheStats(
    val memory: MemoryCacheStats?,
    val disk: DiskCacheStats?,
)

/**
 * Reads Coil's memory and disk cache usage. Call off the main thread: reading
 * the disk cache stats can initialize it and touch the filesystem. [readDisk]
 * is false on hosts without a filesystem cache (the browser), where Coil's
 * default disk cache is empty and must not be touched.
 */
internal fun readImageCacheStats(
    imageLoader: ImageLoader,
    readDisk: Boolean,
): ImageCacheStats {
    val memory = imageLoader.memoryCache?.let {
        MemoryCacheStats(
            entries = it.keys.size.toLong(),
            usedBytes = it.size,
            maxBytes = it.maxSize,
        )
    }
    val disk = if (readDisk) {
        imageLoader.diskCache?.let {
            DiskCacheStats(
                path = it.directory.toString(),
                usedBytes = it.size,
                maxBytes = it.maxSize,
            )
        }
    } else {
        null
    }
    return ImageCacheStats(memory = memory, disk = disk)
}
