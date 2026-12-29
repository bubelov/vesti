package org.vestifeed.ui

import androidx.compose.runtime.Composable
import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.setSingletonImageLoaderFactory
import coil3.disk.DiskCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.svg.SvgDecoder
import okio.Path.Companion.toPath
import org.vestifeed.http.vestiFetchHttpClient

/**
 * Ceiling for Coil's disk cache. Coil's 2%-of-free-space formula and 10 MiB
 * minimum stay in effect; only its default 250 MiB upper bound is raised so
 * hosts with plenty of free space can keep more images cached.
 */
const val IMAGE_DISK_CACHE_MAX_BYTES: Long = 1024L * 1024 * 1024

/**
 * Installs Coil's singleton loader with a Ktor network fetcher, so entry
 * images load on every target (the Android/JVM defaults already work, but wasm
 * needs the fetch to be explicit).
 *
 * [diskCacheDirectory] is the host's persistent cache directory, or null on
 * hosts without a filesystem cache (the browser). The host creates it before
 * calling this, because Coil measures its free space when building the cache.
 *
 * Image URLs are passed through the same-origin feed proxy where CORS would
 * otherwise block them (see `org.vestifeed.platform.proxiedUrl`). The fetcher
 * carries the Vesti [userAgent] so image servers see the same client string as
 * every other request.
 *
 * The loader is built from [vestiImageLoaderComponents] so tests can exercise
 * the same decoder set.
 */
@OptIn(ExperimentalCoilApi::class)
@Composable
fun VestiImageLoader(userAgent: String, diskCacheDirectory: String? = null) {
    setSingletonImageLoaderFactory { context ->
        ImageLoader.Builder(context)
            .components { vestiImageLoaderComponents(userAgent) }
            .apply {
                if (diskCacheDirectory != null) {
                    withVestiImageDiskCache(diskCacheDirectory)
                }
            }
            .build()
    }
}

/**
 * Configures Coil's disk cache at [directory] with the raised upper bound.
 * Hosts must create the directory before building the loader; see
 * [VestiPlatform.imageCacheDirectory].
 */
@OptIn(ExperimentalCoilApi::class)
internal fun ImageLoader.Builder.withVestiImageDiskCache(directory: String): ImageLoader.Builder =
    diskCache {
        DiskCache.Builder()
            .directory(directory.toPath())
            .maximumMaxSizeBytes(IMAGE_DISK_CACHE_MAX_BYTES)
            .build()
    }

/**
 * The fetcher and decoders every Vesti image loader carries.
 *
 * The SVG decoder is registered explicitly rather than left to Coil's service
 * loader: blogs publish charts and diagrams as `image/svg+xml`, which Coil's
 * raster decoders reject, and relying on discovery would make those pictures
 * depend on a service file surviving resource shrinking and on every target
 * supporting it.
 */
internal fun ComponentRegistry.Builder.vestiImageLoaderComponents(userAgent: String) {
    add(KtorNetworkFetcherFactory(vestiFetchHttpClient(userAgent)))
    add(SvgDecoder.Factory())
}
