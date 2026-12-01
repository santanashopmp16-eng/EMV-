package br.com.emvlog.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.webkit.CookieManager
import android.webkit.WebSettings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * LOCALIZAÇÃO DO MOTORISTA EM SEGUNDO PLANO (v175).
 * Serviço em primeiro plano (notificação fixa "Enviando sua localização"): o Android NÃO pausa o GPS mesmo com
 * a tela desligada ou com o WhatsApp/Waze por cima — coisa que uma página no navegador não consegue.
 * Manda a posição para o mesmo endereço que a página usa (coleta.php?t=…&acao=gps), com os cookies do app.
 * Para sozinho quando a EMV responde "entregue", quando a página manda parar, ou depois de 12 h (segurança).
 */
class LocalizacaoService : Service(), LocationListener {
    companion object {
        const val CANAL = "emv_localizacao"
        const val NOTIF = 4711
        const val EXTRA_T = "t"
        const val EXTRA_K = "k"
        const val ACAO_PARAR = "br.com.emvlog.app.PARAR_GPS"
        private const val MAX_MS = 12L * 60 * 60 * 1000
        private const val REENVIO_MS = 10_000L   // v211 · parado no trânsito: ainda manda sinal a cada 10 s
        @Volatile var ativo: Boolean = false
            private set

        fun iniciar(ctx: Context, t: String, k: String) {
            val i = Intent(ctx, LocalizacaoService::class.java).putExtra(EXTRA_T, t).putExtra(EXTRA_K, k)
            ContextCompat.startForegroundService(ctx, i)
        }
        fun parar(ctx: Context) { ctx.stopService(Intent(ctx, LocalizacaoService::class.java)) }

        /** Só letras e números (o código do link) — nada de montar URL com texto qualquer. */
        fun limpo(s: String?): String = (s ?: "").filter { it.isLetterOrDigit() }.take(64)
    }

    private val main = Handler(Looper.getMainLooper())
    private val rede = Executors.newSingleThreadExecutor()
    private var lm: LocationManager? = null
    private var fused: com.google.android.gms.location.FusedLocationProviderClient? = null
    @Volatile private var ultFix = 0L
    private val cbFused = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) { r.lastLocation?.let { onLocationChanged(it) } }
    }
    private var wake: PowerManager.WakeLock? = null
    private var t = ""; private var k = ""
    private var ult: Location? = null
    @Volatile private var ultEnvio = 0L
    @Volatile private var enviando = false
    private var inicio = 0L
    private val ua: String by lazy {
        getSharedPreferences("emv_app", MODE_PRIVATE).getString("ua", null)
            ?: try { WebSettings.getDefaultUserAgent(this) } catch (_: Exception) { "EMV-Android" }
    }

    private val reenvio = object : Runnable {
        override fun run() {
            if (System.currentTimeMillis() - inicio > MAX_MS) { stopSelf(); return }
            ult?.let { if (System.currentTimeMillis() - ultEnvio > REENVIO_MS) enviar(it) }
            // v225 · GPS calado há 12 s: pede uma leitura nova na hora (e religa os avisos se precisar)
            if (System.currentTimeMillis() - ultFix > 12_000) pedirAgora()
            main.postDelayed(this, 3_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACAO_PARAR) { stopSelf(); return START_NOT_STICKY }
        val nt = limpo(intent?.getStringExtra(EXTRA_T)); val nk = limpo(intent?.getStringExtra(EXTRA_K))
        if (nt.length < 10 || nk.isEmpty()) { if (!ativo) stopSelf(); return START_NOT_STICKY }
        t = nt; k = nk
        criarCanal()
        val n = notificacao()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(NOTIF, n)
        } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        if (!ativo) ligar()
        return START_REDELIVER_INTENT   // se o Android matar o serviço, ele volta com o mesmo link
    }

    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun ligar() {
        val fino = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val grosso = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fino && !grosso) { stopSelf(); return }
        ativo = true; inicio = System.currentTimeMillis()
        try {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EMV:localizacao").apply { setReferenceCounted(false); acquire(MAX_MS) }
        } catch (_: Exception) {}
        // v225 · 1º: GPS "fundido" do Google (satélites + Wi-Fi + antenas), posição a cada 2 s, o mais estável com a tela apagada
        try {
            val f = LocationServices.getFusedLocationProviderClient(this); fused = f
            val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2_000L).setMinUpdateIntervalMillis(1_000L).setMinUpdateDistanceMeters(0f).setWaitForAccurateLocation(false).build()
            f.requestLocationUpdates(req, cbFused, Looper.getMainLooper())
            f.lastLocation.addOnSuccessListener { it?.let { l -> if (ult == null || l.time > ult!!.time) { ult = l; enviar(l) } } }
        } catch (_: Exception) { fused = null }
        // 2º (reserva): o GPS direto do aparelho, caso o celular não tenha os serviços do Google
        val m = getSystemService(Context.LOCATION_SERVICE) as LocationManager; lm = m
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try { if (m.isProviderEnabled(p)) m.requestLocationUpdates(p, 2_000L, 0f, this, Looper.getMainLooper()) } catch (_: Exception) {}
            try { m.getLastKnownLocation(p)?.let { if (ult == null || it.time > ult!!.time) ult = it } } catch (_: Exception) {}
        }
        ult?.let { enviar(it) }
        main.postDelayed(reenvio, 3_000)
    }

    @Volatile private var forcar = false
    @Volatile private var ultPedido = 0L

    @SuppressLint("MissingPermission")
    private fun pedirAgora() {
        try { fused?.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)?.addOnSuccessListener { it?.let { l -> onLocationChanged(l) } } } catch (_: Exception) {}
    }

    override fun onLocationChanged(l: Location) {
        ultFix = System.currentTimeMillis()
        // GPS bom ganha da rede; posição de rede só entra se a do GPS estiver velha ou pior
        val a = ult
        if (a != null && l.time < a.time) return   // chegou fora de ordem: fica a mais nova
        if (a != null && l.provider == LocationManager.NETWORK_PROVIDER && a.provider == LocationManager.GPS_PROVIDER &&
            l.time - a.time < 30_000 && l.accuracy > a.accuracy) return
        ult = l
        if (forcar || System.currentTimeMillis() - ultEnvio >= 3_000) enviar(l)   // v225 · tempo real: a cada 3 s em movimento (v229: na hora quando a Torre pede)
    }
    @Deprecated("Android antigo") override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    private fun enviar(l: Location) {
        if (enviando || t.isEmpty()) return
        enviando = true; ultEnvio = System.currentTimeMillis(); forcar = false
        val corpo = JSONObject().put("k", k).put("lat", l.latitude).put("lng", l.longitude).put("acc", l.accuracy.toDouble())
            .put("nativo", 1).put("v", BuildConfig.VERSION_NAME)
            .put("idade", ((System.currentTimeMillis() - l.time) / 1000).coerceIn(0, 3600))   // v225 · há quanto tempo o GPS mediu
            .apply { if (l.hasSpeed()) put("spd", l.speed.toDouble()) }.toString()
        val base = BuildConfig.SITE_URL.trimEnd('/')
        val alvo = "$base/coleta.php?t=$t&acao=gps"
        rede.execute {
            var fim = false
            try {
                val c = URL(alvo).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.connectTimeout = 15_000; c.readTimeout = 20_000; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Accept", "application/json")
                c.setRequestProperty("User-Agent", ua)
                CookieManager.getInstance().getCookie(base)?.let { c.setRequestProperty("Cookie", it) }   // mesmo "passe" do site (hospedagem)
                c.outputStream.use { it.write(corpo.toByteArray()) }
                val txt = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
                c.disconnect()
                val j = try { JSONObject(txt) } catch (_: Exception) { null }
                if (j != null && j.optBoolean("entregue")) fim = true
                // v229 · a Torre tocou em "Atualizar localização": pega uma leitura nova do GPS e manda na hora
                if (j != null && j.optBoolean("agora")) { val pd = j.optLong("pedido"); if (pd != ultPedido) { ultPedido = pd; main.post { forcar = true; pedirAgora() } } }
                if (c.responseCode == 403) fim = true   // link trocado/inválido: não fica gastando bateria
            } catch (_: Exception) { /* sem internet: tenta de novo no próximo ciclo */ }
            enviando = false
            if (fim) main.post { stopSelf() }
        }
    }

    private fun criarCanal() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CANAL) == null)
                nm.createNotificationChannel(NotificationChannel(CANAL, "Localização da entrega", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Mostra quando o app está enviando a sua localização para a EMV acompanhar a entrega."
                })
        }
    }

    private fun notificacao(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val abrir = PendingIntent.getActivity(this, 1,
            Intent(this, MainActivity::class.java).setData(android.net.Uri.parse(BuildConfig.SITE_URL.trimEnd('/') + "/coleta.php?t=" + t))
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val parar = PendingIntent.getService(this, 2, Intent(this, LocalizacaoService::class.java).setAction(ACAO_PARAR), flags)
        return NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("EMV · enviando sua localização")
            .setContentText("Até a entrega. Pode usar o WhatsApp, o Waze ou bloquear a tela.")
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(abrir)
            .addAction(0, "Parar", parar)
            .build()
    }

    override fun onDestroy() {
        ativo = false
        main.removeCallbacksAndMessages(null)
        try { lm?.removeUpdates(this) } catch (_: Exception) {}
        try { fused?.removeLocationUpdates(cbFused) } catch (_: Exception) {}
        try { wake?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        rede.shutdown()
        super.onDestroy()
    }
}
