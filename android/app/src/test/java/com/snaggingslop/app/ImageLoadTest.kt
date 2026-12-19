package com.snaggingslop.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.SingletonImageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
// Robolectric lacks ImageDecoder, which Coil uses on API 28+; on 27 it uses BitmapFactory.
@Config(sdk = [27])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageLoadTest {
    @Test
    fun thumbnailLoadsFromServer() = runBlocking {
        val rig = TestRig(ApplicationProvider.getApplicationContext())
        rig.online()
        rig.repo.sync()
        val photo = rig.repo.snags.first().flatMap { it.photos }.first()
        val url = TestServer.url + photo.thumbUrl
        val result = SingletonImageLoader.get(rig.context).execute(ImageRequest.Builder(rig.context).data(url).build())
        if (result is ErrorResult) throw AssertionError("load failed: $url", result.throwable)
        assertTrue(result is SuccessResult)
    }
}
