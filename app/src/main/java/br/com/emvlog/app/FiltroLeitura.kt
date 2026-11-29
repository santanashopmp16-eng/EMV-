package br.com.emvlog.app

/**
 * Regras de validação dos códigos (sem dependência do Android: testadas em app/src/test).
 * São as MESMAS do leitor web da EMV (leitor.js → gtinOk), para o resultado ser igual nos dois motores.
 */
object Gtin {
    /** Dígito verificador GTIN (EAN-8, UPC-A, EAN-13, DUN-14). Outros tamanhos: não se aplica (true). */
    fun digitoOk(c: String): Boolean {
        if (c.isEmpty() || !c.all { it in '0'..'9' }) return true
        if (c.length != 8 && c.length !in 12..14) return true
        val d = c.map { it - '0' }
        val chk = d.last()
        var s = 0
        var k = 0
        for (i in d.size - 2 downTo 0) {
            s += d[i] * (if (k % 2 == 0) 3 else 1)
            k++
        }
        return (10 - s % 10) % 10 == chk
    }

    /** O código lido pode ser aceito? (formato com o tamanho certo + dígito verificador quando existe) */
    fun valido(codigo: String, formato: String): Boolean {
        if (codigo.isEmpty()) return false
        val num = codigo.all { it in '0'..'9' }
        return when (formato) {
            "ean_13" -> num && codigo.length == 13 && digitoOk(codigo)
            "ean_8" -> num && codigo.length == 8 && digitoOk(codigo)
            "upc_a" -> num && codigo.length == 12 && digitoOk(codigo)
            "upc_e" -> num && codigo.length in 6..8
            "itf" -> num && codigo.length >= 10 && digitoOk(codigo)       // ITF curto = pedaço de código
            "code_39" -> codigo.length >= 4 && digitoOk(codigo)
            "qr_code" -> true                                             // QR tem correção de erro própria
            else -> digitoOk(codigo)                                      // Code 128 e outros
        }
    }
}

/**
 * Decide QUANDO um código lido vira uma bipagem:
 *  - confirmação: o mesmo código em [confirmar] quadros dentro de [janelaMs] (QR: 1 quadro). Zero leitura errada.
 *  - deduplicação inteligente: enquanto o código continua na frente da câmera, não conta de novo;
 *    depois que ele SAI da mira por [ausenciaMs], ao voltar conta outra vez (recontagem legítima do mesmo EAN).
 * Os tempos vêm de fora (agoraMs), então é 100% testável.
 */
class FiltroLeitura(
    var confirmar: Int = 2,
    var janelaMs: Long = 500,
    var ausenciaMs: Long = 450,
) {
    private var cand = ""
    private var candN = 0
    private var candT = 0L
    private var ultimo = ""
    private var ultimoVisto = 0L

    var rejeitados = 0
        private set

    fun zerar() {
        cand = ""; candN = 0; candT = 0L; ultimo = ""; ultimoVisto = 0L
    }

    /** Um quadro mostrou [codigo]. Devolve true quando deve ser entregue (bipado) agora. */
    fun receber(codigo: String, formato: String, agoraMs: Long): Boolean {
        if (!Gtin.valido(codigo, formato)) { rejeitados++; return false }
        // o mesmo código parado na mira: só renova o "ainda está aqui"
        if (codigo == ultimo && agoraMs - ultimoVisto < ausenciaMs) {
            ultimoVisto = agoraMs
            return false
        }
        if (codigo == cand && agoraMs - candT <= janelaMs) candN++ else { cand = codigo; candN = 1 }
        candT = agoraMs
        val precisa = if (formato == "qr_code") 1 else confirmar.coerceAtLeast(1)
        if (candN < precisa) return false
        ultimo = codigo
        ultimoVisto = agoraMs
        cand = ""; candN = 0
        return true
    }
}

/** Latência e taxa de leitura da sessão (para medir o leitor em aparelhos reais). */
class Estatisticas {
    var quadros = 0L; private set
    var leituras = 0L; private set
    var falhas = 0L
    private var inicio = 0L
    private val lat = LongArray(200)
    private var nLat = 0
    private val proc = LongArray(200)
    private var nProc = 0

    fun iniciar(agoraMs: Long) { quadros = 0; leituras = 0; falhas = 0; inicio = agoraMs; nLat = 0; nProc = 0 }
    fun quadro(procMs: Long) { quadros++; proc[(nProc++) % proc.size] = procMs }
    fun leitura(latMs: Long) { leituras++; if (latMs >= 0) lat[(nLat++) % lat.size] = latMs }

    private fun media(a: LongArray, n: Int): Long { val k = minOf(n, a.size); return if (k == 0) -1 else a.take(k).sum() / k }
    private fun p95(a: LongArray, n: Int): Long { val k = minOf(n, a.size); if (k == 0) return -1; val s = a.take(k).sorted(); return s[((k - 1) * 95) / 100] }

    fun fps(agoraMs: Long): Double { val t = (agoraMs - inicio) / 1000.0; return if (t > 0) quadros / t else 0.0 }
    fun latMedia() = media(lat, nLat)
    fun latP95() = p95(lat, nLat)
    fun procMedia() = media(proc, nProc)
}
