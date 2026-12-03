package com.aodes.catalog.admin

import android.content.Context
import android.net.Uri
import com.aodes.catalog.data.CatalogRepository
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

class ZipPackImporter(
    private val context: Context,
    private val repository: CatalogRepository
) {

    fun importFromUri(uri: Uri): Result<String> {
        return runCatching {
            val tempZip = File(context.cacheDir, "import_pack_${System.currentTimeMillis()}.zip")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempZip).use { out -> input.copyTo(out) }
            } ?: error("Не удалось открыть выбранный файл")

            try {
                installZipFile(tempZip)
            } finally {
                tempZip.delete()
            }
        }
    }

    fun importFromUrl(urlString: String): Result<String> {
        return runCatching {
            val trimmed = urlString.trim()
            require(trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                "Ссылка должна начинаться с http:// или https://"
            }
            val tempZip = File(context.cacheDir, "download_pack_${System.currentTimeMillis()}.zip")
            val conn = (URL(trimmed).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 30000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "AodesCatalogAndroid/1.0")
            }
            try {
                if (conn.responseCode !in 200..299) {
                    error("Ошибка сервера: HTTP ${conn.responseCode}")
                }
                conn.inputStream.use { input: InputStream ->
                    FileOutputStream(tempZip).use { out -> input.copyTo(out) }
                }
                installZipFile(tempZip)
            } finally {
                conn.disconnect()
                tempZip.delete()
            }
        }
    }

    private fun installZipFile(zipFile: File): String {
        val stagingDir = File(context.cacheDir, "staging_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            extractZip(zipFile, stagingDir)

            val children = stagingDir.listFiles()?.filter { !it.name.startsWith("__MACOSX") } ?: emptyList()
            val packRoot = if (children.size == 1 && children[0].isDirectory &&
                !File(children[0], "bundle_manifest.json").exists() &&
                !File(children[0], "catalog.json").exists()
            ) {
                children[0]
            } else {
                stagingDir
            }

            val bundleFile = File(packRoot, "bundle_manifest.json")
            if (bundleFile.exists()) {
                val bundleObj = JSONObject(bundleFile.readText(Charsets.UTF_8))
                val packsArr = bundleObj.optJSONArray("packs")
                require(packsArr != null && packsArr.length() > 0) { "Пакет-сборка не содержит каталогов" }

                val installedTitles = mutableListOf<String>()
                for (i in 0 until packsArr.length()) {
                    val pObj = packsArr.optJSONObject(i) ?: continue
                    val relPath = pObj.optString("path").takeIf { it.isNotBlank() } ?: continue
                    val subDir = File(packRoot, relPath)
                    if (subDir.exists() && subDir.isDirectory) {
                        val title = installSinglePackDir(subDir, pObj.optString("pack_id"))
                        installedTitles.add(title)
                    }
                }
                require(installedTitles.isNotEmpty()) { "Не удалось установить ни один каталог из сборки" }
                repository.markFirstRealUpdateCompletedAndRemoveDemo()
                return "Загружено каталогов (${installedTitles.size}): ${installedTitles.joinToString(", ")}"
            }

            val title = installSinglePackDir(packRoot, null)
            repository.markFirstRealUpdateCompletedAndRemoveDemo()
            return "Загружен каталог: $title"
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private fun installSinglePackDir(packRoot: File, fallbackId: String?): String {
        val manifestFile = File(packRoot, "manifest.json")
        val manifestObj = if (manifestFile.exists()) {
            JSONObject(manifestFile.readText(Charsets.UTF_8))
        } else {
            JSONObject()
        }

        val catalogRel = manifestObj.optString("catalog_file").takeIf { it.isNotBlank() } ?: "catalog.json"
        val catalogFile = File(packRoot, catalogRel)
        require(catalogFile.exists()) { "В папке пакета не найден $catalogRel" }

        val catalogObj = JSONObject(catalogFile.readText(Charsets.UTF_8))
        val rawId = manifestObj.optString("pack_id")
            .ifBlank { fallbackId ?: "" }
            .ifBlank { catalogObj.optString("model") }
            .ifBlank { "pack_${System.currentTimeMillis()}" }
        val packId = sanitizeId(rawId)

        val targetDir = File(repository.getPacksRoot(), packId)
        if (targetDir.exists()) {
            targetDir.deleteRecursively()
        }
        copyDirectory(packRoot, targetDir)
        normalizeSchemePaths(targetDir, catalogRel)

        return manifestObj.optString("model")
            .ifBlank { catalogObj.optString("model") }
            .ifBlank { packId }
    }

    private fun normalizeSchemePaths(targetDir: File, catalogRel: String) {
        val catalogFile = File(targetDir, catalogRel)
        if (!catalogFile.exists()) return
        val obj = runCatching { JSONObject(catalogFile.readText(Charsets.UTF_8)) }.getOrNull() ?: return
        val nodes = obj.optJSONArray("nodes") ?: return
        for (i in 0 until nodes.length()) {
            val node = nodes.optJSONObject(i) ?: continue
            val localPath = node.optString("local_scheme_path")
            if (localPath.isNotBlank()) {
                val fileName = File(localPath).name
                if (File(targetDir, "schemes/$fileName").exists()) {
                    node.put("local_scheme_path", fileName)
                }
            }
        }
        catalogFile.writeText(obj.toString(2), Charsets.UTF_8)
    }

    private fun extractZip(zipFile: File, destDir: File) {
        val canonicalDest = destDir.canonicalPath
        ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                val canonicalOut = outFile.canonicalPath
                require(canonicalOut.startsWith(canonicalDest + File.separator) || canonicalOut == canonicalDest) {
                    "Некорректный путь в архиве: ${entry.name}"
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun copyDirectory(src: File, dst: File) {
        if (src.isDirectory) {
            dst.mkdirs()
            src.listFiles()?.forEach { child ->
                if (!child.name.startsWith("__MACOSX")) {
                    copyDirectory(child, File(dst, child.name))
                }
            }
        } else {
            dst.parentFile?.mkdirs()
            src.copyTo(dst, overwrite = true)
        }
    }

    private fun sanitizeId(input: String): String {
        val clean = input.lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_')
        return clean.ifBlank { "catalog_pack" }
    }
}
