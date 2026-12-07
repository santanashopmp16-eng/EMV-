package br.com.emvlog.app

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max

/**
 * NITIDEZ DA IMAGEM (foco) — mede, no próprio quadro da câmera, se a imagem está borrada.
 *
 * O foco contínuo do Android às vezes "trava" longe ou perto demais (comum em Samsung) e a imagem fica toda
 * embaçada. Antes o app refazia o foco às cegas a cada 3,5 s sem leitura, mesmo com a imagem nítida: a lente
 * ficava "caçando" o foco e borrava de novo. Agora:
 *  - mede o contraste das bordas no centro do quadro (onde fica a mira), barato: ~15 mil pontos por quadro;
 *  - só pede foco quando a imagem está borrada de verdade, no máximo a cada 1,5 s;
 *  - imagem nítida = não mexe no foco;
 *  - borrada por mais de 2,5 s = avisa a página ("afaste um pouco ou toque na imagem").
 * Sem Android aqui dentro: dá para testar no computador (NitidezTest).
 */
object Nitidez {
    /**
     * Contraste médio das bordas (0 a ~255) no retângulo central do plano Y (luminância).
     * Normalizado pelo brilho, para não confundir ambiente escuro com imagem borrada.
     */
    fun medir(y: ByteBuffer, rowStride: Int, pixStride: Int, w: Int, h: Int, fx: Float = 0.6f, fy: Float = 0.45f): Float {
        if (w < 16 || h < 16) return 0f
        val x0 = ((w * (1 - fx)) / 2).toInt(); val x1 = w - x0 - 3
        val y0 = ((h * (1 - fy)) / 2).toInt(); val y1 = h - y0 - 3
        val passoX = max(1, (x1 - x0) / 160); val passoY = max(1, (y1 - y0) / 90)
        var grad = 0L; var luz = 0L; var n = 0
        var yy = y0
        while (yy < y1) {
            val base = yy * rowStride
            var xx = x0
            while (xx < x1) {
                val i = base + xx * pixStride
                val p = y.get(i).toInt() and 0xFF
                val dx = (y.get(i + 2 * pixStride).toInt() and 0xFF) - p
                val dy = (y.get(i + 2 * rowStride).toInt() and 0xFF) - p
                grad += abs(dx) + abs(dy); luz += p; n++
                xx += passoX
            }
            yy += passoY
        }
        if (n == 0) return 0f
        val g = grad.toFloat() / n
        val l = luz.toFloat() / n
        return g * 128f / max(l, 24f)
    }
}

/** Decide quando pedir foco e quando avisar que a imagem está borrada. */
class PoliticaFoco(
    private val minimo: Float = 5f,         // abaixo disso a imagem está borrada (qualquer cena)
    private val queda: Float = 0.45f,       // caiu para menos de 45% do melhor recente = perdeu o foco
    private val intervalo: Long = 1500,     // menor tempo entre dois pedidos de foco
    private val avisoMs: Long = 2500,       // borrada por esse tempo = avisa a página
) {
    var pico = 0f; private set
    private var borradoDesde = -1L
    private var ultPedido = -100_000L
    private var tentativasSemMelhora = 0
    private var avisado = false

    data class Decisao(val focar: Boolean, val aviso: Boolean?)   // aviso: true = mostrar, false = tirar, null = nada muda

    fun quadro(n: Float, agora: Long): Decisao {
        pico = max(n, pico * 0.985f)
        val borrado = n < minimo || (pico > minimo * 3 && n < pico * queda)
        if (!borrado) {
            borradoDesde = -1L; tentativasSemMelhora = 0
            val tirar = if (avisado) { avisado = false; false } else null
            return Decisao(false, tirar)
        }
        if (borradoDesde < 0) borradoDesde = agora
        // várias tentativas sem melhorar (parede lisa, sem nada para focar): espera mais entre uma e outra
        val espera = if (tentativasSemMelhora >= 3) intervalo * 4 else intervalo
        var focar = false
        if (agora - borradoDesde >= 300 && agora - ultPedido >= espera) { focar = true; ultPedido = agora; tentativasSemMelhora++ }
        var aviso: Boolean? = null
        if (!avisado && agora - borradoDesde >= avisoMs) { avisado = true; aviso = true }
        return Decisao(focar, aviso)
    }

    fun zerar() { pico = 0f; borradoDesde = -1L; ultPedido = -100_000L; tentativasSemMelhora = 0; avisado = false }
}
