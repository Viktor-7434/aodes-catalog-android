package com.aodes.catalog.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class CatalogRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("aodes_catalog_prefs", Context.MODE_PRIVATE)
    private val storeDir = File(context.filesDir, "catalog_store").apply { mkdirs() }
    private val catalogsRoot = File(storeDir, "packs").apply { mkdirs() }

    fun hasCompletedFirstRealUpdate(): Boolean {
        return prefs.getBoolean("first_real_update_done", false)
    }

    fun markFirstRealUpdateCompletedAndRemoveDemo() {
        prefs.edit().putBoolean("first_real_update_done", true).apply()
        val demoDir = File(catalogsRoot, "demo_stub_v1")
        if (demoDir.exists()) {
            demoDir.deleteRecursively()
        }
    }

    fun ensureInitialCatalogs() {
        if (!hasCompletedFirstRealUpdate() && catalogsRoot.listFiles()?.none { it.isDirectory } == true) {
            copyAssetFolder("demo_pack", File(catalogsRoot, "demo_stub_v1"))
        }
    }

    private fun copyAssetFolder(assetPath: String, destDir: File) {
        val assetManager = context.assets
        val entries = assetManager.list(assetPath) ?: return
        if (entries.isEmpty()) {
            destDir.parentFile?.mkdirs()
            assetManager.open(assetPath).use { input ->
                FileOutputStream(destDir).use { output ->
                    input.copyTo(output)
                }
            }
        } else {
            destDir.mkdirs()
            for (name in entries) {
                copyAssetFolder("$assetPath/$name", File(destDir, name))
            }
        }
    }

    fun getPacksRoot(): File = catalogsRoot

    fun buildCatalogsJsonArray(): String {
        ensureInitialCatalogs()
        val arr = JSONArray()
        val dirs = catalogsRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: emptyList()

        for (dir in dirs) {
            if (hasCompletedFirstRealUpdate() && dir.name == "demo_stub_v1") {
                continue
            }
            val manifestFile = File(dir, "manifest.json")
            val manifestObj = if (manifestFile.exists()) {
                runCatching { JSONObject(manifestFile.readText(Charsets.UTF_8)) }.getOrNull()
            } else null

            val catalogRel = manifestObj?.optString("catalog_file")?.takeIf { it.isNotBlank() } ?: "catalog.json"
            val catalogFile = File(dir, catalogRel)
            if (!catalogFile.exists()) continue

            val catalogObj = runCatching { JSONObject(catalogFile.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
            val isDemo = catalogObj.optBoolean("is_demo_stub", false) || (manifestObj?.optBoolean("is_demo_stub", false) == true)
            if (hasCompletedFirstRealUpdate() && isDemo) continue

            val title = manifestObj?.optString("model")?.takeIf { it.isNotBlank() }
                ?: catalogObj.optString("model")?.takeIf { it.isNotBlank() }
                ?: dir.name

            val item = JSONObject()
            item.put("id", dir.name)
            item.put("title", title)
            item.put("isDemoStub", isDemo)
            item.put("baseUri", File(dir, "schemes").toURI().toString())
            item.put("data", catalogObj)
            arr.put(item)
        }
        return arr.toString()
    }
}
