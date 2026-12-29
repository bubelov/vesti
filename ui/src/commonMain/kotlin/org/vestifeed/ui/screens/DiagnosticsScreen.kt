package org.vestifeed.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.platform.ioDispatcher
import org.vestifeed.ui.AppState
import org.vestifeed.ui.diagnostics.DiskCacheStats
import org.vestifeed.ui.diagnostics.ImageCacheStats
import org.vestifeed.ui.diagnostics.readImageCacheStats
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.audio_cache
import org.vestifeed.ui.resources.disk_cache
import org.vestifeed.ui.resources.entries
import org.vestifeed.ui.resources.files
import org.vestifeed.ui.resources.image_cache
import org.vestifeed.ui.resources.location
import org.vestifeed.ui.resources.memory_cache
import org.vestifeed.ui.resources.not_available_on_this_platform
import org.vestifeed.ui.stats.StatsEntry
import org.vestifeed.ui.stats.StatsScreen
import org.vestifeed.ui.stats.StatsSection

/**
 * Read-only cache diagnostics, opened from Settings: Coil's memory and disk
 * image caches plus the host's audio enclosure cache. The snapshot is taken on
 * the IO dispatcher when the screen opens, since reading the disk caches can
 * initialize them and touch the filesystem.
 */
@Composable
fun DiagnosticsScreen(state: AppState) {
    val context = LocalPlatformContext.current
    val imageLoader = SingletonImageLoader.get(context)
    var stats by remember { mutableStateOf<DiagnosticsStats?>(null) }

    LaunchedEffect(Unit) {
        stats = withContext(ioDispatcher) {
            val image = readImageCacheStats(
                imageLoader = imageLoader,
                // The browser has no filesystem cache; touching Coil's default
                // disk cache there is meaningless and may throw.
                readDisk = state.platform.imageCacheDirectory != null,
            )
            DiagnosticsStats(
                image = image,
                audio = state.platform.audioCacheStats(),
            )
        }
    }

    val loaded = stats
    if (loaded == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    StatsScreen(sections = diagnosticsSections(loaded))
}

private data class DiagnosticsStats(
    val image: ImageCacheStats,
    val audio: DiskCacheStats?,
)

@Composable
private fun diagnosticsSections(stats: DiagnosticsStats): List<StatsSection> {
    val unavailable = stringResource(Res.string.not_available_on_this_platform)
    return buildList {
        add(
            StatsSection(
                key = "image-cache",
                title = stringResource(Res.string.image_cache),
                icon = MaterialSymbols.Image,
                entries = listOf(
                    StatsEntry(
                        label = stringResource(Res.string.disk_cache),
                        value = stats.image.disk?.let { cacheUsage(it.usedBytes, it.maxBytes) }
                            ?: unavailable,
                        details = stats.image.disk?.let { disk ->
                            buildList {
                                disk.path?.let {
                                    add(StatsEntry(stringResource(Res.string.location), it))
                                }
                            }
                        } ?: emptyList(),
                    ),
                    StatsEntry(
                        label = stringResource(Res.string.memory_cache),
                        value = stats.image.memory?.let { cacheUsage(it.usedBytes, it.maxBytes) }
                            ?: unavailable,
                        details = stats.image.memory?.let { memory ->
                            listOf(
                                StatsEntry(
                                    label = stringResource(Res.string.entries),
                                    value = formatCount(memory.entries),
                                ),
                            )
                        } ?: emptyList(),
                    ),
                ),
            ),
        )

        add(
            StatsSection(
                key = "audio-cache",
                title = stringResource(Res.string.audio_cache),
                icon = MaterialSymbols.Headphones,
                entries = listOf(
                    StatsEntry(
                        label = stringResource(Res.string.disk_cache),
                        value = stats.audio?.let { formatBytes(it.usedBytes) } ?: unavailable,
                        details = stats.audio?.let { audio ->
                            buildList {
                                audio.path?.let {
                                    add(StatsEntry(stringResource(Res.string.location), it))
                                }
                                audio.fileCount?.let {
                                    add(
                                        StatsEntry(
                                            label = stringResource(Res.string.files),
                                            value = formatCount(it),
                                        ),
                                    )
                                }
                            }
                        } ?: emptyList(),
                    ),
                ),
            ),
        )
    }
}

/** Formats a cache's usage, adding its maximum when the cache has a cap. */
internal fun cacheUsage(usedBytes: Long, maxBytes: Long?): String =
    if (maxBytes != null) {
        "${formatBytes(usedBytes)} / ${formatBytes(maxBytes)}"
    } else {
        formatBytes(usedBytes)
    }
