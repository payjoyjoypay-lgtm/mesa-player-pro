package com.mesaplayerpro

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import androidx.documentfile.provider.DocumentFile
import android.os.Bundle
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.FilterInputStream
import java.io.InputStream
import android.media.audiofx.Equalizer
import android.media.audiofx.BassBoost
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var globalEqualizer: Equalizer? = null
    private var globalBassBoost: BassBoost? = null
    private var musicTreeUri: Uri? = null

    private val folderTreePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                try {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    contentResolver.takePersistableUriPermission(uri, flags)
                    musicTreeUri = uri
                    getSharedPreferences("mesa_player", MODE_PRIVATE).edit()
                        .putString("music_tree_uri", uri.toString()).apply()
                    if (::webView.isInitialized) webView.evaluateJavascript(
                        "window.musicFolderReady && window.musicFolderReady()", null
                    )
                } catch (e: Exception) {
                    status("Não foi possível acessar essa pasta: ${e.message ?: "permissão negada"}")
                }
            }
        }


    private val musicPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) loadMusicLibrary()
            else status("Permissão para acessar músicas negada.")
        }

    private val audioPicker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            pendingFileCallback?.onReceiveValue(uris.toTypedArray())
            pendingFileCallback = null
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                try {
                    val serviceIntent = Intent(this, AudioCaptureService::class.java).apply {
                        action = AudioCaptureService.ACTION_START
                        putExtra(AudioCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                        putExtra(AudioCaptureService.EXTRA_RESULT_DATA, result.data)
                    }
                    ContextCompat.startForegroundService(this, serviceIntent)
                    status("Iniciando captura de áudio...")
                } catch (e: Exception) {
                    status("Não foi possível iniciar o serviço de captura: ${e.message ?: "erro do Android"}. O vídeo continua disponível.")
                }
            } else {
                status("Autorização de captura não concedida. O vídeo continua disponível.")
            }
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) requestProjection() else status("Permissão de áudio negada.")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        musicTreeUri = getSharedPreferences("mesa_player", MODE_PRIVATE)
            .getString("music_tree_uri", null)?.let { Uri.parse(it) }
        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = true
        webView.settings.allowFileAccess = true
        webView.settings.allowContentAccess = true
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback
                return try {
                    audioPicker.launch(arrayOf("audio/*"))
                    true
                } catch (e: Exception) {
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = null
                    status("Não foi possível abrir o seletor de músicas.")
                    false
                }
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url ?: return null
                if (url.scheme == "https" && url.host == "com.mesaplayerpro" &&
                    url.pathSegments.size == 2 && url.pathSegments[0] == "media") {
                    val mediaId = url.pathSegments[1].toLongOrNull() ?: return null
                    return openMediaResponse(mediaId, request)
                }
                return super.shouldInterceptRequest(view, request)
            }
        }
        webView.addJavascriptInterface(Bridge(), "MesaNative")
        setContentView(webView)
        val html = assets.open("index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        webView.loadDataWithBaseURL(
            "https://com.mesaplayerpro/", html, "text/html", "UTF-8", null
        )
    }

    override fun onStart() {
        super.onStart()
        CaptureEvents.listener = { message, rms, peak ->
            runOnUiThread {
                status(message)
                if (rms != null && peak != null) {
                    webView.evaluateJavascript(
                        "window.updateAudioMeter && window.updateAudioMeter($rms,$peak)", null
                    )
                    if (rms > 0.0005) webView.evaluateJavascript(
                        "window.setCaptureStatus && window.setCaptureStatus('Sinal de áudio detectado')", null
                    )
                }
            }
        }
    }

    override fun onStop() {
        CaptureEvents.listener = null
        super.onStop()
    }

    private inner class Bridge {
        @android.webkit.JavascriptInterface
        fun setGlobalEffectsEnabled(enabled: Boolean): Boolean {
            return try {
                synchronized(this@MainActivity) {
                    if (enabled) {
                        if (globalEqualizer == null) globalEqualizer = Equalizer(0, 0)
                        if (globalBassBoost == null) globalBassBoost = BassBoost(0, 0)
                        globalEqualizer?.enabled = true
                        globalBassBoost?.enabled = true
                    } else {
                        globalEqualizer?.enabled = false
                        globalBassBoost?.enabled = false
                    }
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        @android.webkit.JavascriptInterface
        fun setGlobalEqBand(frequencyHz: Int, gainDb: Float): Boolean {
            return try {
                synchronized(this@MainActivity) {
                    val eq = globalEqualizer ?: return false
                    val bands = eq.numberOfBands.toInt()
                    if (bands <= 0) return false
                    var nearest: Short = 0
                    var distance = Int.MAX_VALUE
                    for (i in 0 until bands) {
                        val centerHz = eq.getCenterFreq(i.toShort()) / 1000
                        val delta = kotlin.math.abs(centerHz - frequencyHz)
                        if (delta < distance) { distance = delta; nearest = i.toShort() }
                    }
                    val range = eq.bandLevelRange
                    val requested = (gainDb * 100f).toInt()
                    eq.setBandLevel(nearest, requested.coerceIn(range[0].toInt(), range[1].toInt()).toShort())
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        @android.webkit.JavascriptInterface
        fun setGlobalBassBoost(enabled: Boolean): Boolean {
            return try {
                synchronized(this@MainActivity) {
                    val boost = globalBassBoost ?: return false
                    boost.setStrength(if (enabled) 650 else 0)
                    boost.enabled = enabled
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        @android.webkit.JavascriptInterface fun scanMusicLibrary() {
            runOnUiThread { requestMusicPermissionAndScan() }
        }

        @android.webkit.JavascriptInterface fun chooseMusicFolder() {
            runOnUiThread { folderTreePicker.launch(musicTreeUri) }
        }

        @android.webkit.JavascriptInterface fun hasMusicFolder(): Boolean = musicTreeUri != null

        @android.webkit.JavascriptInterface fun musicRootName(): String {
            val tree = musicTreeUri ?: return "Escolha uma pasta"
            return try { DocumentFile.fromTreeUri(this@MainActivity, tree)?.name ?: "Minha música" }
            catch (_: Exception) { "Minha música" }
        }

        @android.webkit.JavascriptInterface fun listMusicFolder(parentDocumentId: String): String {
            val tree = musicTreeUri ?: return "[]"
            return try {
                val parentId = if (parentDocumentId.isBlank())
                    DocumentsContract.getTreeDocumentId(tree) else parentDocumentId
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
                val result = JSONArray()
                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE
                )
                contentResolver.query(childrenUri, projection, null, null,
                    "${DocumentsContract.Document.COLUMN_DISPLAY_NAME} COLLATE NOCASE ASC")?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(idCol) ?: continue
                        val name = cursor.getString(nameCol) ?: "Sem nome"
                        val mime = cursor.getString(mimeCol) ?: ""
                        val directory = mime == DocumentsContract.Document.MIME_TYPE_DIR
                        val audio = mime.startsWith("audio/") || name.matches(Regex("(?i).+\\.(mp3|wav|m4a|aac|ogg|flac|opus|wma)$"))
                        // Show audio files and only folders containing audio recursively.
                        if (audio || (directory && folderContainsAudio(tree, id, 0))) {
                            val item = JSONObject()
                                .put("id", id)
                                .put("name", name)
                                .put("directory", directory)
                                .put("uri", DocumentsContract.buildDocumentUriUsingTree(tree, id).toString())
                            if (!cursor.isNull(sizeCol)) item.put("size", cursor.getLong(sizeCol))
                            result.put(item)
                        }
                    }
                }
                result.toString()
            } catch (e: Exception) {
                status("Erro ao abrir pasta: ${e.message ?: "acesso indisponível"}")
                "[]"
            }
        }

        private fun folderContainsAudio(tree: Uri, documentId: String, depth: Int): Boolean {
            if (depth > 8) return false
            return try {
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                )
                var found = false
                contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (!found && cursor.moveToNext()) {
                        val childId = cursor.getString(idCol) ?: continue
                        val childName = cursor.getString(nameCol) ?: ""
                        val mime = cursor.getString(mimeCol) ?: ""
                        val isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR
                        val isAudio = mime.startsWith("audio/") ||
                            listOf(".mp3", ".wav", ".m4a", ".aac", ".ogg", ".flac", ".opus", ".wma")
                                .any { childName.endsWith(it, ignoreCase = true) }
                        found = isAudio || (isDirectory && folderContainsAudio(tree, childId, depth + 1))
                    }
                }
                found
            } catch (_: Exception) {
                false
            }
        }
        @android.webkit.JavascriptInterface fun requestCapture() {
            runOnUiThread {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED) requestProjection()
                else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        @android.webkit.JavascriptInterface fun stopCapture() {
            runOnUiThread {
                stopService(Intent(this@MainActivity, AudioCaptureService::class.java).apply {
                    action = AudioCaptureService.ACTION_STOP
                })
                webView.evaluateJavascript("window.resetAudioMeter && window.resetAudioMeter()", null)
                status("Captura parada.")
            }
        }
    }


    // Expose MediaStore audio through the app's own HTTPS origin. WebView can then
    // decode the stream as same-origin media instead of receiving a raw content:// URI.
    private fun openMediaResponse(mediaId: Long, request: WebResourceRequest): WebResourceResponse? {
        val mediaUri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId.toString())
        return try {
            val descriptor = contentResolver.openAssetFileDescriptor(mediaUri, "r") ?: return null
            val total = descriptor.length
            val range = request.requestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.value
            var start = 0L
            var end = if (total > 0) total - 1 else -1L
            var partial = false
            if (range != null && total > 0) {
                val match = Regex("bytes=(\\d+)-(\\d*)").matchEntire(range.trim())
                if (match != null) {
                    start = match.groupValues[1].toLongOrNull() ?: 0L
                    end = match.groupValues[2].takeIf { it.isNotEmpty() }?.toLongOrNull() ?: end
                    if (start >= total || end < start) {
                        descriptor.close()
                        return WebResourceResponse("text/plain", "UTF-8", 416, "Range Not Satisfiable",
                            mapOf("Content-Range" to "bytes */$total"), InputStream.nullInputStream())
                    }
                    end = end.coerceAtMost(total - 1)
                    partial = true
                }
            }
            val stream = descriptor.createInputStream()
            var skipped = 0L
            while (skipped < start) {
                val count = stream.skip(start - skipped)
                if (count <= 0) break
                skipped += count
            }
            val length = if (total > 0) end - start + 1 else -1L
            val body: InputStream = if (length >= 0) object : FilterInputStream(stream) {
                private var remaining = length
                override fun read(): Int {
                    if (remaining <= 0) return -1
                    val value = super.read()
                    if (value >= 0) remaining--
                    return value
                }
                override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                    if (remaining <= 0) return -1
                    val read = super.read(buffer, offset, minOf(count.toLong(), remaining).toInt())
                    if (read > 0) remaining -= read
                    return read
                }
            } else stream
            val headers = mutableMapOf("Accept-Ranges" to "bytes", "Cache-Control" to "no-store")
            if (length >= 0) headers["Content-Length"] = length.toString()
            if (partial) headers["Content-Range"] = "bytes $start-$end/$total"
            val mime = contentResolver.getType(mediaUri) ?: "audio/mpeg"
            WebResourceResponse(mime, null, if (partial) 206 else 200,
                if (partial) "Partial Content" else "OK", headers, body)
        } catch (_: Exception) {
            null
        }
    }

    private fun requestMusicPermissionAndScan() {
        val permission = if (Build.VERSION.SDK_INT >= 33)
            Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
            loadMusicLibrary()
        } else {
            musicPermissionLauncher.launch(permission)
        }
    }

    private fun loadMusicLibrary() {
        Thread {
            val result = JSONArray()
            try {
                val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.RELATIVE_PATH,
                    MediaStore.Audio.Media.MIME_TYPE
                )
                // Do not rely on IS_MUSIC: many Android/OEM media scanners leave it unset.
                // Query the audio collection and let MediaStore return indexed audio files.
                val selection: String? = null
                contentResolver.query(collection, projection, selection, null,
                    "${MediaStore.Audio.Media.RELATIVE_PATH} ASC, ${MediaStore.Audio.Media.DISPLAY_NAME} COLLATE NOCASE ASC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                    val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.RELATIVE_PATH)
                    val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: continue
                        val path = (cursor.getString(pathCol) ?: "Music/").trim('/')
                        val uri = Uri.withAppendedPath(collection, id.toString())
                        result.put(JSONObject()
                            .put("id", id.toString())
                            .put("name", name)
                            .put("path", path)
                            .put("directory", false)
                            .put("uri", "https://com.mesaplayerpro/media/$id")
                            .put("mime", cursor.getString(mimeCol) ?: "audio/*"))
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { status("Erro ao localizar músicas: ${e.message ?: "acesso indisponível"}") }
            }
            val json = result.toString()
            runOnUiThread {
                if (::webView.isInitialized) {
                    val safe = org.json.JSONObject.quote(json)
                    webView.evaluateJavascript("window.musicLibraryReady && window.musicLibraryReady($safe)", null)
                    status(if (result.length() > 0) "${result.length()} músicas encontradas." else "Nenhuma música encontrada no armazenamento.")
                }
            }
        }.start()
    }

    private fun requestProjection() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun status(message: String) {
        if (::webView.isInitialized) {
            val safe = message.replace("\\", "\\\\").replace("'", "\\'")
            webView.evaluateJavascript("window.setCaptureStatus && window.setCaptureStatus('$safe')", null)
        }
    }

    override fun onDestroy() {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        CaptureEvents.listener = null
        try { globalEqualizer?.enabled = false; globalEqualizer?.release() } catch (_: Exception) {}
        try { globalBassBoost?.enabled = false; globalBassBoost?.release() } catch (_: Exception) {}
        globalEqualizer = null
        globalBassBoost = null
        webView.destroy()
        super.onDestroy()
    }
}