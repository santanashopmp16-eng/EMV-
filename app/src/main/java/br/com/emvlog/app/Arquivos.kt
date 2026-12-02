package br.com.emvlog.app

import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

/**
 * Tudo que a página faz com ARQUIVOS continua funcionando dentro do app:
 *  - <input type="file"> (foto da nota/pick list, anexos): galeria, arquivos ou câmera do celular
 *  - downloads (CSV, PDF, planilhas): com o login da sessão; os gerados na página (blob/data) também
 */
class Arquivos(private val act: ComponentActivity) {
    private var cb: ValueCallback<Array<Uri>>? = null
    private var fotoUri: Uri? = null
    private var fotoArq: File? = null

    private val escolha = act.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val c = cb ?: return@registerForActivityResult
        cb = null
        var res: Array<Uri>? = WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data)
        if ((res == null || res.isEmpty()) && r.resultCode == Activity.RESULT_OK && (fotoArq?.length() ?: 0L) > 0L) {
            res = arrayOf(fotoUri!!)
        }
        c.onReceiveValue(res)
    }

    fun escolher(callback: ValueCallback<Array<Uri>>, p: WebChromeClient.FileChooserParams): Boolean {
        cb?.onReceiveValue(null)
        cb = callback
        val tipos = p.acceptTypes.joinToString(",").lowercase()
        val imagem = tipos.isBlank() || tipos.contains("image")
        val podeCamera = ContextCompat.checkSelfPermission(act, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val camera = if (imagem && podeCamera) intentCamera() else null
        return try {
            val i = if (p.isCaptureEnabled && camera != null) camera
            else {
                val conteudo = p.createIntent()
                if (p.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) conteudo.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                Intent.createChooser(conteudo, "Escolher arquivo").also { ch ->
                    if (camera != null) ch.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera))
                }
            }
            escolha.launch(i)
            true
        } catch (_: Exception) {
            cb = null
            callback.onReceiveValue(null)
            false
        }
    }

    private fun intentCamera(): Intent? = try {
        val dir = File(act.cacheDir, "fotos").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
        val f = File(dir, "foto-${System.currentTimeMillis()}.jpg")
        fotoArq = f
        fotoUri = FileProvider.getUriForFile(act, act.packageName + ".arquivos", f)
        Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, fotoUri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (_: Exception) { null }

    /** Download pedido pela página (link normal com login da sessão). */
    fun baixar(url: String, ua: String, disposicao: String?, mime: String?) {
        if (url.startsWith("data:")) { salvarDataUrl(url, URLUtil.guessFileName(url, disposicao, mime)); return }
        if (url.startsWith("blob:")) return   // tratado pela página (app-nativo.js manda o conteúdo pela ponte)
        try {
            val nome = URLUtil.guessFileName(url, disposicao, mime)
            val req = DownloadManager.Request(Uri.parse(url))
                .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url) ?: "")
                .addRequestHeader("User-Agent", ua)
                .setMimeType(mime)
                .setTitle(nome)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
.also {
                    // Android 10+: pasta Downloads pública sem permissão; antes disso, a pasta do app (também sem permissão)
                    if (Build.VERSION.SDK_INT >= 29) it.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, nome)
                    else it.setDestinationInExternalFilesDir(act, Environment.DIRECTORY_DOWNLOADS, nome)
                }
            (act.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            Toast.makeText(act, "Download de $nome…", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(act, "Não consegui baixar: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** Arquivo gerado na própria página (blob: ou data:), recebido pela ponte como data URL. */
    fun salvarDataUrl(dataUrl: String, nomeSugerido: String) {
        try {
            val virgula = dataUrl.indexOf(',')
            if (virgula < 0) return
            val cab = dataUrl.substring(5, virgula)
            val mime = cab.substringBefore(';').ifBlank { "application/octet-stream" }
            val bytes = if (cab.contains(";base64")) Base64.decode(dataUrl.substring(virgula + 1), Base64.DEFAULT)
            else Uri.decode(dataUrl.substring(virgula + 1)).toByteArray()
            var nome = nomeSugerido.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "arquivo" }
            if (!nome.contains('.')) MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { nome += ".$it" }
            val uri: Uri? = if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, nome)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                }
                act.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)?.also { u ->
                    act.contentResolver.openOutputStream(u)?.use { it.write(bytes) }
                }
            } else {
                val dir = act.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: act.filesDir
                val f = File(dir, nome); f.writeBytes(bytes)
                FileProvider.getUriForFile(act, act.packageName + ".arquivos", f)
            }
            Toast.makeText(act, "Salvo em Downloads: $nome", Toast.LENGTH_LONG).show()
            if (uri != null) try {
                act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (_: Exception) {}
        } catch (e: Exception) {
            Toast.makeText(act, "Não consegui salvar o arquivo: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
