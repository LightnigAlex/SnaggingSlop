package com.snaggingslop.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.snaggingslop.app.data.Api
import com.snaggingslop.app.data.PhotoImporter
import com.snaggingslop.app.data.Prefs
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.data.ServerConfig
import com.snaggingslop.app.data.SnagDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assume
import java.io.File

/**
 * These tests talk to a real Snagging server. Start one (npm start) and run:
 *   SNAGS_SERVER=http://127.0.0.1:3000 ./gradlew testDebugUnitTest
 * Without SNAGS_SERVER they're skipped.
 */
object TestServer {
    val url: String
        get() {
            val u = System.getenv("SNAGS_SERVER").orEmpty()
            Assume.assumeTrue("SNAGS_SERVER not set", u.isNotEmpty())
            return u.trimEnd('/')
        }

    /** A port nothing listens on, to simulate the NAS being out of reach. */
    const val UNREACHABLE = "http://127.0.0.1:9"
}

class TestRig(val context: Context) {
    init {
        org.robolectric.shadows.ShadowLog.stream = System.out
    }

    val db = SnagDb.create(context, inMemory = true)
    val prefs = Prefs(context)
    val api = Api(prefs)
    val repo = Repository(db, api, prefs, PhotoImporter(context), CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val dao = db.dao()

    fun online() = prefs.save(ServerConfig(TestServer.url))
    fun offline() = prefs.save(ServerConfig(TestServer.UNREACHABLE))

    /** A landscape test photo stored with EXIF "rotate 90" — like a phone held upright. */
    fun photo(name: String, w: Int = 3200, h: Int = 2400, rotate: Boolean = true): Uri {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(196, 132, 72))
        val p = Paint().apply { color = Color.rgb(40, 60, 160); textSize = h / 5f; isAntiAlias = true }
        c.drawText(name, w * 0.1f, h * 0.6f, p)
        val f = File(context.cacheDir, "$name.jpg")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        if (rotate) ExifInterface(f).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        return Uri.fromFile(f)
    }
}
