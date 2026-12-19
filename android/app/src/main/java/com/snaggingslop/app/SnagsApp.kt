package com.snaggingslop.app

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.snaggingslop.app.data.Api
import com.snaggingslop.app.data.PhotoImporter
import com.snaggingslop.app.data.Prefs
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.data.SnagDb
import com.snaggingslop.app.data.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

class SnagsApp : Application(), SingletonImageLoader.Factory {
    val appScope = CoroutineScope(SupervisorJob())
    val prefs by lazy { Prefs(this) }
    val api by lazy { Api(prefs) }
    val repository by lazy {
        Repository(
            db = SnagDb.create(this),
            api = api,
            prefs = prefs,
            photos = PhotoImporter(this),
            scope = appScope,
            scheduleRetry = { SyncWorker.schedule(this) },
            prefetch = { urls ->
                val loader = SingletonImageLoader.get(this)
                urls.forEach { loader.enqueue(ImageRequest.Builder(this).data(it).build()) }
            },
        )
    }

    /** Photos come from the NAS through the same HTTP client (and login) as the API. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { api.client })) }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("photo-cache"))
                    .maxSizeBytes(400L * 1024 * 1024)
                    .build()
            }
            .crossfade(true)
            .build()
}
