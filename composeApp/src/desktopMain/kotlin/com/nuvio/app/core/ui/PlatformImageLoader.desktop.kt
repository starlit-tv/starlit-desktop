package com.nuvio.app.core.ui

import coil3.ImageLoader
import coil3.Uri
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.fetch.Fetcher
import coil3.memory.MemoryCache
import coil3.network.NetworkFetcher
import coil3.network.cachecontrol.CacheControlCacheStrategy
import com.nuvio.app.core.concurrent.createLowPriorityDispatcher
import com.nuvio.app.core.storage.DesktopStorage
import okio.Path.Companion.toOkioPath

private val DesktopImageDecodeDispatcher = createLowPriorityDispatcher(
    namePrefix = "starlit-img-decode",
    maxThreads = ((Runtime.getRuntime().availableProcessors() - 1) / 2).coerceIn(1, 3),
)

internal actual val platformProvidesImageLoader: Boolean = false

@OptIn(ExperimentalCoilApi::class)
internal actual fun createPlatformImageNetworkFetcher(): Fetcher.Factory<Uri> =
    NetworkFetcher.Factory(
        networkClient = { DesktopImageNetworkClient },
        cacheStrategy = { CacheControlCacheStrategy() },
    )

internal actual fun ImageLoader.Builder.configurePlatformImageLoader(): ImageLoader.Builder {
    return memoryCache {
        MemoryCache.Builder()
            .maxSizeBytes(160L * 1024 * 1024)
            .build()
    }.diskCache {
        DiskCache.Builder()
            .directory(DesktopStorage.cacheDir.resolve("coil-image-cache").toOkioPath())
            .maxSizeBytes(256L * 1024 * 1024)
            .build()
    }.decoderCoroutineContext(DesktopImageDecodeDispatcher)
        .components {
            add(SkiaGifDecoder.Factory())
        }
}
