package io.github.sanieldous.napreceiver.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import io.github.sanieldous.napreceiver.BuildConfig
import io.github.sanieldous.napreceiver.core.stream.LogFile
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * N4, issue #142: the whole diagnostic log as a text file. Shared, it is written into the cache of
 * the app and handed to the app the user picks through a content address that only that app may
 * read; no permission for storage is needed. Saved, it goes where the user chose in the file picker
 * of Android. Only the newest shared file is kept, and clearing the log deletes it as well.
 */
object LogExport {

    /** Under the cache of the app; `res/xml/log_paths.xml` names the same folder. */
    private const val DIR = "logs"

    fun authority(context: Context): String = context.packageName + ".logs"

    fun head(now: LocalDateTime = LocalDateTime.now()): LogFile.Head = LogFile.Head(
        appVersion = BuildConfig.VERSION_NAME,
        flavor = BuildConfig.FLAVOR,
        androidRelease = Build.VERSION.RELEASE,
        apiLevel = Build.VERSION.SDK_INT,
        // The model, never the name the owner gave the phone.
        phoneModel = "${Build.MANUFACTURER} ${Build.MODEL}",
        timeZone = ZoneId.systemDefault().id,
        written = now,
    )

    fun fileName(now: LocalDateTime = LocalDateTime.now()): String = LogFile.name(now, BuildConfig.VERSION_NAME)

    /** Off the main thread: writes the file to share, in place of the one before, and gives its address. */
    fun writeForSharing(context: Context): Uri {
        val now = LocalDateTime.now()
        val dir = File(context.cacheDir, DIR)
        deleteShared(context)
        dir.mkdirs()
        val file = File(dir, fileName(now))
        file.writeText(DiagnosticLog.fileText(head(now)), Charsets.UTF_8)
        return FileProvider.getUriForFile(context, authority(context), file)
    }

    /** Off the main thread: writes the whole log to [uri], a file the user chose. */
    fun saveTo(context: Context, uri: Uri) {
        val text = DiagnosticLog.fileText(head())
        // "wt": a file chosen again is replaced, not written over at its start.
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    /** The shared file goes with the log it was written from. */
    fun deleteShared(context: Context) {
        File(context.cacheDir, DIR).listFiles()?.forEach { it.delete() }
    }

    /**
     * The share sheet of Android for the file at [uri]. The grant to read it travels with the
     * intent and its clip, so that the chosen app may open it, and only that one.
     */
    fun shareIntent(context: Context, uri: Uri, subject: String): Intent {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newUri(context.contentResolver, subject, uri)
        return Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
