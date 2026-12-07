package br.com.emvlog.app

import android.app.ActivityManager
import android.content.Context
import android.graphics.RectF
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Size
import android.view.View
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.ZoomSuggestionOptions
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * MOTOR DE LEITURA NATIVO: CameraX + Google ML Kit, 100% no aparelho.
 *
 * - Câmera traseira principal, foco automático contínuo, toque para focar, pinça para zoom.
 * - Foco vigiado pela nitidez do quadro: borrou → foca de novo na mira; nítido → não mexe (sem "caçar" foco).
 * - Análise quadro a quadro com KEEP_ONLY_LATEST: nunca acumula fila; quadro que chega com o leitor ocupado é descartado.
 * - Resolução de análise escolhida pela capacidade do aparelho (1920×1080 ou 1280×720) e reduzida sozinha se ficar lento.
 * - Autozoom do ML Kit (código pequeno/distante), limitado ao zoom físico da câmera.
 * - Só vale o código que está na MIRA (área recebida da página), o mais perto da linha central.
 * - Confirmação + deduplicação no [FiltroLeitura]; bip/vibração na hora; o código vai para a página por um evento.
 * - A gravação (estoque/conferência) acontece na página, depois, sem atrasar a leitura.
 */
class ScannerEngine(
    private val ctx: Context,
    private val dono: LifecycleOwner,
    private val preview: PreviewView,
    private val emitir: (JSONObject) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val exec: ExecutorService = Executors.newSingleThreadExecutor()
    private var controller: LifecycleCameraController? = null
    @Volatile private var leitor: BarcodeScanner? = null
    @Volatile private var ativo = false
    @Volatile private var pausado = false

    // mira em pixels da PreviewView
    @Volatile private var roi: RectF? = null
    @Volatile private var vw = 0
    @Volatile private var vh = 0
    @Volatile private var formatos: List<Int> = FORMATOS_BARRAS
    @Volatile private var comSom = true
    @Volatile private var comVibra = true
    @Volatile private var autoZoom = true
    @Volatile private var zoomMax = 1f
    private var altaRes = true
    private var resReduzida = false

    private val filtro = FiltroLeitura()
    private val stats = Estatisticas()
    @Volatile private var ultLeitura = 0L
    @Volatile private var ultFoco = 0L
    private val politicaFoco = PoliticaFoco()   // só mexe no foco quando a imagem está borrada (Nitidez.kt)
    private var quadroN = 0L
    private var tom: ToneGenerator? = null
    private val desligar = Runnable { soltarCamera() }

    init {
        preview.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> vw = v.width; vh = v.height }
    }

    /** Liga a câmera (ou reaproveita a que já está aberta) e começa a ler. Chamar na thread principal. */
    fun iniciar(op: JSONObject) {
        main.removeCallbacks(desligar)
        aplicar(op)
        filtro.zerar()
        stats.iniciar(SystemClock.elapsedRealtime())
        ultLeitura = SystemClock.elapsedRealtime(); ultFoco = ultLeitura
        politicaFoco.zerar()
        preview.visibility = View.VISIBLE
        val c = controller ?: criarCamera()
        recriarLeitor()
        c.setImageAnalysisAnalyzer(exec, analisador)
        ativo = true; pausado = false
        main.postDelayed({ if (ativo) focar() }, 450)   // primeiro foco no centro da mira, logo que a câmera abre
        emitir(JSONObject().put("evento", "estado").put("estado", "pronta")
            .put("resolucao", if (altaRes && !resReduzida) "1920x1080" else "1280x720")
            .put("lanterna", c.cameraInfo?.hasFlashUnit() == true))
    }

    private fun criarCamera(): LifecycleCameraController {
        altaRes = aparelhoForte()
        val c = LifecycleCameraController(ctx)
        c.setCameraSelector(CameraSelector.DEFAULT_BACK_CAMERA)
        c.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
        c.setImageAnalysisBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        c.setImageAnalysisResolutionSelector(resolucao(altaRes))
        c.setPreviewResolutionSelector(resolucao(altaRes))
        c.setTapToFocusEnabled(true)
        c.setPinchToZoomEnabled(true)
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE) // TextureView: fica certinho atrás da página
        preview.setScaleType(PreviewView.ScaleType.FILL_CENTER)
        preview.setController(c)
        c.bindToLifecycle(dono)
        var avisada = false
        c.getZoomState().observe(dono) { z ->
            if (z == null) return@observe
            if (abs(z.maxZoomRatio - zoomMax) > 0.01f) { zoomMax = z.maxZoomRatio; if (ativo) recriarLeitor() }
            if (!avisada) {
                avisada = true
                emitir(JSONObject().put("evento", "camera").put("lanterna", c.cameraInfo?.hasFlashUnit() == true).put("zoomMax", zoomMax.toDouble()))
            }
        }
        controller = c
        return c
    }

    private fun resolucao(alta: Boolean): ResolutionSelector = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(ResolutionStrategy(if (alta) Size(1920, 1080) else Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
        .build()

    private fun aparelhoForte(): Boolean {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return !am.isLowRamDevice && am.memoryClass >= 192 && Runtime.getRuntime().availableProcessors() >= 6
    }

    private fun aplicar(op: JSONObject) {
        val fs = op.optJSONArray("formatos")
        if (fs != null) {
            val l = ArrayList<Int>()
            for (i in 0 until fs.length()) FORMATO_ML[fs.optString(i)]?.let { l.add(it) }
            if (l.isNotEmpty()) formatos = l
        }
        filtro.confirmar = op.optInt("confirmar", 2)
        filtro.ausenciaMs = op.optLong("repetir", 450).coerceIn(250, 3000)
        comSom = op.optBoolean("som", true)
        comVibra = op.optBoolean("vibrar", true)
        autoZoom = op.optBoolean("autozoom", true)
        op.optJSONObject("mira")?.let { regiao(it) }
    }

    /** Mira em pixels CSS da página → pixels da PreviewView (página e câmera ocupam a tela inteira). */
    fun regiao(m: JSONObject) {
        val larguraCss = m.optDouble("vw", 0.0)
        val w = if (vw > 0) vw else preview.width
        if (larguraCss <= 0 || w <= 0) return
        val k = (w / larguraCss).toFloat()
        roi = RectF(m.optDouble("x").toFloat() * k, m.optDouble("y").toFloat() * k,
            (m.optDouble("x") + m.optDouble("w")).toFloat() * k, (m.optDouble("y") + m.optDouble("h")).toFloat() * k)
    }

    fun opcoes(op: JSONObject) {
        val antes = formatos
        aplicar(op)
        if (antes != formatos && ativo) recriarLeitor()
    }

    private fun recriarLeitor() {
        val b = BarcodeScannerOptions.Builder()
        val f = formatos
        b.setBarcodeFormats(f[0], *f.drop(1).toIntArray())
        if (autoZoom && zoomMax > 1.05f) {
            b.setZoomSuggestionOptions(
                ZoomSuggestionOptions.Builder { r ->
                    main.post { controller?.setZoomRatio(min(r, zoomMax)) }
                    true
                }.setMaxSupportedZoomRatio(min(zoomMax, 4f)).build()
            )
        }
        val novo = BarcodeScanning.getClient(b.build())
        val velho = leitor
        leitor = novo
        exec.execute { try { velho?.close() } catch (_: Exception) {} }
    }

    fun pausar(p: Boolean) { pausado = p; if (!p) filtro.zerar() }

    /** Para de ler. A câmera fica aquecida por 15 s (reabrir é instantâneo) e depois é liberada (bateria/temperatura). */
    fun parar() {
        ativo = false
        controller?.clearImageAnalysisAnalyzer()
        controller?.enableTorch(false)
        preview.visibility = View.INVISIBLE
        main.removeCallbacks(desligar)
        main.postDelayed(desligar, 15_000)
    }

    fun soltarCamera() {
        main.removeCallbacks(desligar)
        ativo = false
        controller?.clearImageAnalysisAnalyzer()
        controller?.unbind()
        preview.setController(null)
        controller = null
        preview.visibility = View.GONE
    }

    fun destruir() {
        soltarCamera()
        try { leitor?.close() } catch (_: Exception) {}
        leitor = null
        tom?.release(); tom = null
        exec.shutdown()
        try { exec.awaitTermination(300, TimeUnit.MILLISECONDS) } catch (_: Exception) {}
    }

    fun lanterna(on: Boolean): Boolean {
        val c = controller ?: return false
        if (c.cameraInfo?.hasFlashUnit() != true) return false
        c.enableTorch(on); return true
    }

    fun zoom(r: Float) { controller?.setZoomRatio(max(1f, min(r, zoomMax))) }

    /** Foco no ponto (pixels CSS da página); sem ponto = centro da mira. */
    fun focar(xCss: Double = -1.0, yCss: Double = -1.0, larguraCss: Double = 0.0) {
        val toque = xCss >= 0 && larguraCss > 0
        val c = controller ?: return
        val w = if (vw > 0) vw else preview.width
        val (x, y) = if (xCss >= 0 && larguraCss > 0) {
            val k = (w / larguraCss).toFloat(); Pair(xCss.toFloat() * k, yCss.toFloat() * k)
        } else roi?.let { Pair(it.centerX(), it.centerY()) } ?: Pair(w / 2f, (if (vh > 0) vh else preview.height) / 2f)
        val p = preview.meteringPointFactory.createPoint(x, y)
        // automático: só o foco (medir a luz num ponto pequeno escurecia a imagem); toque: foco e luz, como no app de câmera
        val acao = FocusMeteringAction.Builder(p, if (toque) FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE else FocusMeteringAction.FLAG_AF)
            .setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        c.cameraControl?.startFocusAndMetering(acao)
    }

    fun estatisticas(): JSONObject {
        val agora = SystemClock.elapsedRealtime()
        return JSONObject().put("evento", "stats")
            .put("quadros", stats.quadros).put("leituras", stats.leituras).put("rejeitados", filtro.rejeitados)
            .put("falhas", stats.falhas).put("fps", Math.round(stats.fps(agora) * 10) / 10.0)
            .put("latenciaMedia", stats.latMedia()).put("latenciaP95", stats.latP95()).put("processamentoMedio", stats.procMedia())
            .put("resolucao", if (altaRes && !resReduzida) "1920x1080" else "1280x720")
            .put("zoomMax", zoomMax.toDouble())
    }

    // ===================== análise dos quadros (thread do leitor) =====================

    @OptIn(ExperimentalGetImage::class)
    private val analisador = ImageAnalysis.Analyzer { proxy: ImageProxy ->
        val media = proxy.image
        val l = leitor
        if (media == null || l == null || !ativo || pausado) { proxy.close(); return@Analyzer }
        val rot = proxy.imageInfo.rotationDegrees
        val iw = if (rot % 180 == 0) proxy.width else proxy.height
        val ih = if (rot % 180 == 0) proxy.height else proxy.width
        val ts = proxy.imageInfo.timestamp
        val t0 = SystemClock.elapsedRealtime()
        // nitidez a cada 2 quadros (barato): imagem borrada → pede foco; borrada por muito tempo → avisa a página
        if (quadroN++ % 2L == 0L) {
            try {
                val pl = proxy.planes[0]
                val n = Nitidez.medir(pl.buffer, pl.rowStride, pl.pixelStride, proxy.width, proxy.height)
                val d = politicaFoco.quadro(n, t0)
                if (d.focar) { ultFoco = t0; main.post { if (ativo) focar() } }
                if (d.aviso != null) emitir(JSONObject().put("evento", "foco").put("nitido", !d.aviso).put("nitidez", n.toDouble()))
            } catch (_: Exception) {}
        }
        l.process(InputImage.fromMediaImage(media, rot))
            .addOnSuccessListener(exec) { lista -> tratar(lista, iw, ih, ts, t0) }
            .addOnFailureListener(exec) { stats.falhas++ }
            .addOnCompleteListener(exec) { proxy.close() }
    }

    private fun tratar(lista: List<Barcode>, iw: Int, ih: Int, ts: Long, t0: Long) {
        val agora = SystemClock.elapsedRealtime()
        val proc = agora - t0
        stats.quadro(proc)
        reduzirSeLento()
        if (!ativo || pausado) return
        // imagem (em pé) → tela: mesma conta do FILL_CENTER da PreviewView
        val w = vw.toFloat(); val h = vh.toFloat()
        val k = if (w > 0 && h > 0) max(w / iw, h / ih) else 1f
        val ox = (iw * k - w) / 2f; val oy = (ih * k - h) / 2f
        val mira = roi
        val folga = mira?.let { RectF(it.left - it.width() * 0.1f, it.top - it.height() * 0.25f, it.right + it.width() * 0.1f, it.bottom + it.height() * 0.25f) }
        var melhor: Barcode? = null
        var melhorD = Float.MAX_VALUE
        for (b in lista) {
            if (b.rawValue.isNullOrEmpty()) continue
            val bb = b.boundingBox
            if (bb != null && folga != null && w > 0) {
                val r = RectF(bb.left * k - ox, bb.top * k - oy, bb.right * k - ox, bb.bottom * k - oy)
                if (!RectF.intersects(r, folga)) continue          // fora da mira: o operador não mirou nele
                val d = abs(r.centerY() - folga.centerY()) + abs(r.centerX() - folga.centerX()) * 0.25f
                if (d < melhorD) { melhorD = d; melhor = b }
            } else if (melhor == null) melhor = b
        }
        val b = melhor
        if (b == null) return   // o foco agora é cuidado pela nitidez do quadro (PoliticaFoco), não às cegas
        val fmt = NOME_FORMATO[b.format] ?: "desconhecido"
        var cod = b.rawValue ?: return
        if (fmt != "qr_code") cod = cod.replace(Regex("\\s"), "")
        if (!filtro.receber(cod, fmt, agora)) return
        ultLeitura = agora; ultFoco = agora
        val lat: Long = if (ts > 0) (SystemClock.elapsedRealtimeNanos() - ts) / 1_000_000L else -1L
        val latOk: Long = if (lat in 0L..3000L) lat else proc
        stats.leitura(latOk)
        retorno()
        emitir(JSONObject().put("evento", "leu").put("codigo", cod).put("formato", fmt).put("ms", latOk).put("proc", proc))
    }

    /** Aparelho mais fraco que o esperado (>110 ms por quadro em Full HD): passa para 1280×720 uma vez. */
    private fun reduzirSeLento() {
        if (!altaRes || resReduzida || stats.quadros < 40 || stats.quadros % 20 != 0L) return
        if (stats.procMedia() > 110) {
            resReduzida = true
            main.post { controller?.setImageAnalysisResolutionSelector(resolucao(false)) }
        }
    }

    private fun retorno() {
        if (comVibra) vibrar()
        if (comSom) {
            try {
                val t = tom ?: ToneGenerator(AudioManager.STREAM_MUSIC, 85).also { tom = it }
                t.startTone(ToneGenerator.TONE_PROP_BEEP, 70)
            } catch (_: Exception) {}
        }
    }

    private fun vibrar() {
        try {
            val v: Vibrator = if (Build.VERSION.SDK_INT >= 31) {
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE))
            else @Suppress("DEPRECATION") v.vibrate(35)
        } catch (_: Exception) {}
    }

    companion object {
        val FORMATOS_BARRAS = listOf(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E,
            Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39, Barcode.FORMAT_ITF)
        val FORMATO_ML = mapOf(
            "ean_13" to Barcode.FORMAT_EAN_13, "ean_8" to Barcode.FORMAT_EAN_8, "upc_a" to Barcode.FORMAT_UPC_A,
            "upc_e" to Barcode.FORMAT_UPC_E, "code_128" to Barcode.FORMAT_CODE_128, "code_39" to Barcode.FORMAT_CODE_39,
            "itf" to Barcode.FORMAT_ITF, "qr_code" to Barcode.FORMAT_QR_CODE, "data_matrix" to Barcode.FORMAT_DATA_MATRIX,
            "pdf417" to Barcode.FORMAT_PDF417, "codabar" to Barcode.FORMAT_CODABAR,
        )
        val NOME_FORMATO = FORMATO_ML.entries.associate { (k, v) -> v to k }
    }
}
