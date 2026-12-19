package app.lawnchair.recents

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.android.quickstep.util.ImageActionUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Actions « Capture », « Partager » et « Lens » appliquées à la miniature d'une carte. */
internal object RecentsImageActions {
    private const val TAG = "RecentsImageActions"
    private const val LENS_PACKAGE = "com.google.ar.lens"

    fun isLensAvailable(context: Context): Boolean = context.packageManager.getLaunchIntentForPackage(LENS_PACKAGE) != null

    /** Enregistre la miniature dans Images/Screenshots, sans permission de stockage. */
    suspend fun saveScreenshot(context: Context, bitmap: Bitmap): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "Screenshot_$stamp.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Screenshots")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)) {
                "MediaStore a refusé la création de l'image"
            }
            try {
                val output = checkNotNull(resolver.openOutputStream(uri)) { "Flux de sortie indisponible" }
                output.use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Compression PNG impossible" } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Throwable) {
                resolver.delete(uri, null, null)
                throw e
            }
        }.onFailure { Log.w(TAG, "Enregistrement de la capture impossible", it) }.isSuccess
    }

    /** Ouvre le menu de partage (ou Lens) avec la miniature en image PNG. */
    suspend fun share(context: Context, bitmap: Bitmap, viaLens: Boolean): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val uri = ImageActionUtils.getImageUri(bitmap, null, context, TAG)
            val send = Intent(Intent.ACTION_SEND)
                .setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(null, uri)
            if (viaLens) send.setPackage(LENS_PACKAGE)
            val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            withContext(Dispatchers.Main) { context.startActivity(chooser) }
        }.onFailure { Log.w(TAG, "Partage impossible", it) }.isSuccess
    }
}
