package com.aodes.catalog

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.aodes.catalog.admin.ZipPackImporter
import com.aodes.catalog.data.CatalogRepository
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val adminLogin = "admin"
    private val adminPassword = "admin"

    private lateinit var webView: WebView
    private lateinit var repository: CatalogRepository
    private lateinit var importer: ZipPackImporter
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val pickZipLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            runImportOnBackground { importer.importFromUri(uri) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        repository = CatalogRepository(this)
        importer = ZipPackImporter(this, repository)

        webView = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webViewClient = WebViewClient()
            addJavascriptInterface(CatalogBridge(), "AndroidBridge")
        }

        setContentView(webView)
        webView.loadUrl("file:///android_asset/web/index.html")
    }

    private fun showLoginDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val loginInput = EditText(this).apply {
            hint = "Логин"
            setText(adminLogin)
        }
        val passInput = EditText(this).apply {
            hint = "Пароль"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        container.addView(loginInput)
        container.addView(passInput)

        AlertDialog.Builder(this)
            .setTitle("Вход администратора")
            .setView(container)
            .setPositiveButton("Войти") { _, _ ->
                val l = loginInput.text.toString().trim()
                val p = passInput.text.toString()
                if (l == adminLogin && p == adminPassword) {
                    showAdminPanelDialog()
                } else {
                    Toast.makeText(this, "Неверный логин или пароль", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showAdminPanelDialog() {
        val options = arrayOf(
            "Загрузить ZIP-архив с устройства",
            "Загрузить ZIP-архив по ссылке (URL)"
        )
        AlertDialog.Builder(this)
            .setTitle("Режим администратора")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pickZipLauncher.launch("application/zip")
                    1 -> showUrlImportDialog()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun showUrlImportDialog() {
        val urlInput = EditText(this).apply {
            hint = "https://example.com/catalog_pack.zip"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setPadding(48, 24, 48, 16)
        }
        AlertDialog.Builder(this)
            .setTitle("Загрузка архива по ссылке")
            .setView(urlInput)
            .setPositiveButton("Загрузить") { _, _ ->
                val url = urlInput.text.toString().trim()
                if (url.isNotEmpty()) {
                    runImportOnBackground { importer.importFromUrl(url) }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun runImportOnBackground(task: () -> Result<String>) {
        Toast.makeText(this, "Загрузка и распаковка архива...", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            val res = task()
            runOnUiThread {
                res.onSuccess { msg ->
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    webView.evaluateJavascript("initCatalogsFromBridge();", null)
                }.onFailure { err ->
                    Toast.makeText(this, "Ошибка: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun sharePlainText(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, "Отправить список запчастей"))
    }

    private fun saveAndShareCsvFile(fileName: String, content: String) {
        ioExecutor.execute {
            val exportsDir = File(cacheDir, "exports").apply { mkdirs() }
            val outFile = File(exportsDir, fileName)
            FileOutputStream(outFile).use { it.write(content.toByteArray(Charsets.UTF_8)) }

            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
            runOnUiThread {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/csv"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Экспорт CSV"))
            }
        }
    }

    inner class CatalogBridge {
        @JavascriptInterface
        fun getCatalogsJson(): String {
            return repository.buildCatalogsJsonArray()
        }

        @JavascriptInterface
        fun requestAdminLogin() {
            runOnUiThread { showLoginDialog() }
        }

        @JavascriptInterface
        fun shareText(text: String) {
            runOnUiThread { sharePlainText(text) }
        }

        @JavascriptInterface
        fun saveAndShareCsv(fileName: String, content: String) {
            saveAndShareCsvFile(fileName, content)
        }

        @JavascriptInterface
        fun openSchemeViewer(url: String) {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(android.net.Uri.parse(url), "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { startActivity(intent) }
            }
        }
    }

    override fun onDestroy() {
        ioExecutor.shutdown()
        super.onDestroy()
    }
}
