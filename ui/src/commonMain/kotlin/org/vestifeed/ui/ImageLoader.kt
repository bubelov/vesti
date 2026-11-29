package org.vestifeed.ui

import androidx.compose.runtime.Composable
import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.svg.SvgDecoder
import org.vestifeed.http.vestiFetchHttpClient

/**
 * Installs Coil's singleton loader with a Ktor network fetcher, so entry
 * images load on every target (the Android/JVM defaults already work, but wasm
 * needs the fetch to be explicit).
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
fun VestiImageLoader(userAgent: String) {
    setSingletonImageLoaderFactory { context ->
        ImageLoader.Builder(context)
            .components { vestiImageLoaderComponents(userAgent) }
            .build()
    }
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
