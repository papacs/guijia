package app.guijia

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

private const val APK = "application/vnd.android.package-archive"
private const val FILE_NAME = "GuiJia-" + BuildConfig.VERSION_NAME + ".apk"

internal fun installerUri(packageName: String) = "content://$packageName.installer/$FILE_NAME"

internal fun shareInstaller(c: Context) {
    if (!c.applicationInfo.splitSourceDirs.isNullOrEmpty()) {
        throw IllegalStateException("请使用电脑端完整安装包")
    }
    val uri = Uri.parse(installerUri(c.packageName))
    val share = Intent(Intent.ACTION_SEND).apply {
        type = APK
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(FILE_NAME, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    c.startActivity(Intent.createChooser(share, "把归家安装包发给家人"))
}

// The caller never supplies a path. Only the system-installed APK is readable.
// No temporary copy on the phone, and no access to preferences, photos or databases.
internal fun isInstallerRequest(app: String, uri: String, mode: String): Boolean =
    mode == "r" && uri == installerUri(app)

class InstallerShare : ContentProvider() {
    override fun onCreate() = true

    private fun apk(uri: Uri, mode: String): File {
        val c = context ?: throw FileNotFoundException()
        if (!isInstallerRequest(c.packageName, uri.toString(), mode) ||
            !c.applicationInfo.splitSourceDirs.isNullOrEmpty()) throw FileNotFoundException()
        return File(c.applicationInfo.sourceDir)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(apk(uri, mode), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun getType(uri: Uri): String? =
        if (context?.let { isInstallerRequest(it.packageName, uri.toString(), "r") } == true) APK
        else null

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor {
        val f = apk(uri, "r")
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            val row = newRow()
            for (key in columns) {
                row.add(when (key) {
                    OpenableColumns.DISPLAY_NAME -> FILE_NAME
                    OpenableColumns.SIZE -> f.length()
                    else -> null
                })
            }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
