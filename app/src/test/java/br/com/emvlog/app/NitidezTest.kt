package br.com.emvlog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class NitidezTest {
    private val w = 640; private val h = 480

    /** Listras pretas e brancas (como um código de barras), com borda dura ou suavizada. */
    private fun listras(borrao: Int): ByteBuffer {
        val b = ByteBuffer.allocate(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0; var c = 0
            for (k in -borrao..borrao) { val xx = (x + k).coerceIn(0, w - 1); s += if ((xx / 6) % 2 == 0) 30 else 220; c++ }
            b.put(y * w + x, (s / c).toByte())
        }
        return b
    }

    @Test fun nitidoMedeAltoEBorradoMedeBaixo() {
        val nitido = Nitidez.medir(listras(0), w, 1, w, h)
        val borrado = Nitidez.medir(listras(12), w, 1, w, h)
        assertTrue("nítido = $nitido", nitido > 30f)
        assertTrue("borrado = $borrado", borrado < 5f)
    }

    @Test fun escuroNaoViraBorrado() {
        val b = listras(0)
        for (i in 0 until w * h) b.put(i, ((b.get(i).toInt() and 0xFF) / 5).toByte())   // 5x mais escuro
        assertTrue(Nitidez.medir(b, w, 1, w, h) > 30f)
    }

    @Test fun imagemNitidaNuncaPedeFoco() {
        val p = PoliticaFoco()
        var pedidos = 0
        for (t in 0L until 20_000L step 66L) if (p.quadro(40f, t).focar) pedidos++
        assertEquals(0, pedidos)
    }

    @Test fun borradaPedeFocoComIntervaloEAvisa() {
        val p = PoliticaFoco()
        for (t in 0L until 2000L step 66L) p.quadro(40f, t)          // nítida
        val pedidos = ArrayList<Long>(); var aviso = -1L
        for (t in 2000L until 6000L step 66L) { val d = p.quadro(3f, t); if (d.focar) pedidos.add(t); if (d.aviso == true) aviso = t }
        assertTrue(pedidos.isNotEmpty())
        assertTrue("primeiro pedido rápido: ${pedidos[0]}", pedidos[0] - 2000L <= 400L)
        for (i in 1 until pedidos.size) assertTrue(pedidos[i] - pedidos[i - 1] >= 1500L)
        assertTrue("avisou em $aviso", aviso in 4400L..4700L)
        // voltou a ficar nítida: tira o aviso
        val d = p.quadro(45f, 6100L)
        assertFalse(d.focar); assertEquals(false, d.aviso)
    }

    @Test fun cenaLisaEsperaMaisDepoisDeTresTentativas() {
        val p = PoliticaFoco()
        val pedidos = ArrayList<Long>()
        for (t in 0L until 20_000L step 66L) if (p.quadro(2f, t).focar) pedidos.add(t)
        assertTrue(pedidos.size in 4..8)
        assertTrue(pedidos[4] - pedidos[3] >= 6000L)
    }
}
