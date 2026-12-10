package com.nuvio.app.core.ui

import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.Fetcher

internal expect fun ImageLoader.Builder.configurePlatformImageLoader(): ImageLoader.Builder

internal expect fun createPlatformImageNetworkFetcher(): Fetcher.Factory<Uri>

/**
 * Returns `true` when the platform already provides a singleton [ImageLoader]
 * (e.g. via `Application` implementing `SingletonImageLoader.Factory` on Android).
 * When `true`, the composable [setSingletonImageLoaderFactory] must be skipped
 * so it doesn't overwrite the platform-provided loader.
 */
internal expect val platformProvidesImageLoader: Boolean