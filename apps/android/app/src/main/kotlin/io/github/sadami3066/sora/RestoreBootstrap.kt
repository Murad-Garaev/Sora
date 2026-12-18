package io.github.sadami3066.sora

import android.app.Application
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * Разовая распаковка данных из архива, вложенного в APK (assets/nm_restore.zip).
 *
 * Зачем: при смене подписи APK Android требует удалить приложение, а вместе с ним
 * исчезают чаты, память и настройки. Архив кладётся внутрь установочного файла,
 * поэтому восстановление не зависит от прав на хранилище и работает на первом запуске.
 *
 * Работает строго один раз: после успешной распаковки ставит маркер files/nm_restore_done.
 * Если архива в APK нет — просто ставит маркер и ничего не делает.
 */
object RestoreBootstrap {
    private const val ASSET = "nm_restore.zip"
    private const val MARKER = "nm_restore_done"
    private val ALLOWED_ROOTS = listOf("files/", "shared_prefs/", "databases/", "datastore/")

    fun run(app: Application) {
        runCatching {
            val marker = File(app.filesDir, MARKER)
            if (marker.exists()) return

            val hasAsset = runCatching { app.assets.open(ASSET).close() }.isSuccess
            if (!hasAsset) {
                marker.writeText("no-asset")
                return
            }

            val dataDir = app.dataDir
            app.assets.open(ASSET).use { raw ->
                ZipInputStream(BufferedInputStream(raw, 1 shl 16)).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val name = entry.name
                        if (name.contains("..") || !ALLOWED_ROOTS.any { name.startsWith(it) }) {
                            zip.closeEntry()
                            continue
                        }
                        val out = File(dataDir, name)
                        if (entry.isDirectory) {
                            out.mkdirs()
                        } else {
                            out.parentFile?.mkdirs()
                            FileOutputStream(out).use { zip.copyTo(it, 1 shl 16) }
                        }
                        zip.closeEntry()
                    }
                }
            }
            marker.writeText(System.currentTimeMillis().toString())
        }
    }
}
