package org.vestifeed.ui

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Size
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The reader draws an entry's pictures through Coil, whose built-in decoders
 * are raster-only. Feeds do publish charts and diagrams as `image/svg+xml`
 * (`bubelov.com/blog/2026/stocks` is one), and without the SVG module they fail
 * with `Failed to Image::makeFromEncoded`, leaving an empty box where the chart
 * should be. This drives [vestiImageLoaderComponents], so it fails if that
 * decoder is ever dropped again.
 */
class ImageLoaderComponentsTest {

    @Test
    fun svgImagesDecode() = runBlocking {
        val context = PlatformContext.INSTANCE
        val loader = ImageLoader.Builder(context)
            .mainCoroutineContext(Dispatchers.Default)
            .components { vestiImageLoaderComponents(userAgent = "vesti-test") }
            .build()

        val result = loader.execute(
            ImageRequest.Builder(context)
                .data(SVG.toByteArray())
                .size(Size.ORIGINAL)
                .build(),
        )
        loader.shutdown()

        val success = result as? SuccessResult
            ?: fail(
                "expected a decoded image, got: " +
                    (result as? coil3.request.ErrorResult)?.throwable,
            )
        assertEquals(80, success.image.width)
        assertEquals(36, success.image.height)
    }

    @Test
    fun configuredDiskCacheUsesTheGivenDirectoryAndRaisedLimit() {
        val tempDir = Files.createTempDirectory("vesti-image-cache").toFile()
        val cacheDir = File(tempDir, "coil3_disk_cache").apply { mkdirs() }
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .components { vestiImageLoaderComponents(userAgent = "vesti-test") }
            .withVestiImageDiskCache(cacheDir.absolutePath)
            .build()
        try {
            val diskCache = loader.diskCache ?: fail("expected a configured disk cache")
            assertEquals(
                cacheDir.absoluteFile,
                File(diskCache.directory.toString()).absoluteFile,
            )
            // Coil computes 2% of free space; only a missing directory falls to
            // the 10 MiB minimum, so a normal filesystem must be above it.
            assertTrue(
                diskCache.maxSize > 10L * 1024 * 1024,
                "expected a limit above 10 MiB, got ${diskCache.maxSize}",
            )
            assertTrue(
                diskCache.maxSize <= IMAGE_DISK_CACHE_MAX_BYTES,
                "expected the raised upper bound, got ${diskCache.maxSize}",
            )
        } finally {
            loader.shutdown()
            tempDir.deleteRecursively()
        }
    }
}

/**
 * A chart-shaped SVG, with the view box the decoder must honour as the
 * intrinsic size. It starts at `<svg` because a source without a declared MIME
 * type is only recognised as SVG by that first byte.
 */
private const val SVG =
    """<svg xmlns="http://www.w3.org/2000/svg" width="80" height="36" viewBox="0 0 80 36">""" +
        """<rect x="0" y="20" width="10" height="16" fill="#4caf50"/>""" +
        """<rect x="10" y="8" width="10" height="28" fill="#e5534b"/>""" +
        """<line x1="0" x2="80" y1="20" y2="20" stroke="#808080"/>""" +
        """</svg>"""
