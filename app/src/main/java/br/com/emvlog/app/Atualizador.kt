package br.com.emvlog.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * v192 · ATUALIZAÇÃO DO APP SOZINHA.
 * O que muda no SISTEMA (o zip instalado em Admin › Atualizar) já aparece no app na hora, porque o app abre o site.
 * Quando sai uma versão nova do PRÓPRIO app (leitor, digital, localização…), ele avisa ao abrir e baixa com um toque.
 * Instalado pela Play Store? Quem atualiza é a Play: aqui não faz nada.
 */
object Atualizador {
    private const val API = "https://api.github.com/repos/santanashopmp16-eng/EMV-/releases/latest"
    private const val INTERVALO = 6L * 60 * 60 * 1000

    private fun daPlay(ctx: Context): Boolean = try {
        val pm = ctx.packageManager
        val inst = if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(ctx.packageName).installingPackageName
                   else @Suppress("DEPRECATION") pm.getInstallerPackageName(ctx.packageName)
        inst == "com.android.vending"
    } catch (_: Exception) { false }

    private fun numero(v: String): Int = Regex("(\\d+)\\s*$").find(v)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    fun verificar(act: Activity) {
        if (daPlay(act)) return
        val pr = act.getSharedPreferences("emv_atualiza", Context.MODE_PRIVATE)
        val agora = System.currentTimeMillis()
        if (agora - pr.getLong("visto", 0) < INTERVALO) return
        pr.edit().putLong("visto", agora).apply()
        Executors.newSingleThreadExecutor().execute {
            try {
                val c = URL(API).openConnection() as HttpURLConnection
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("User-Agent", "EMVApp/" + BuildConfig.VERSION_NAME)
                if (c.responseCode != 200) return@execute
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() }); c.disconnect()
                val tag = j.optString("tag_name")                       // ex.: app-1.0.7
                if (numero(tag) <= numero(BuildConfig.VERSION_NAME)) return@execute
                var apk = ""
                val a = j.optJSONArray("assets")
                if (a != null) for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.optString("name") == "EMV.apk") apk = o.optString("browser_download_url") }
                if (!apk.startsWith("https://")) return@execute
                act.runOnUiThread {
                    if (act.isFinishing) return@runOnUiThread
                    AlertDialog.Builder(act)
                        .setTitle("Nova versão do app EMV")
                        .setMessage("Saiu a versão " + tag.removePrefix("app-") + " do app. Toque em Atualizar: o Chrome baixa o arquivo, e é só tocar nele e em Instalar. Seus dados continuam.")
                        .setPositiveButton("Atualizar") { _, _ ->
                            try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(apk)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                        }
                        .setNegativeButton("Depois", null)
                        .show()
                }
            } catch (_: Exception) { /* sem internet: tenta na próxima abertura */ }
        }
    }
}
