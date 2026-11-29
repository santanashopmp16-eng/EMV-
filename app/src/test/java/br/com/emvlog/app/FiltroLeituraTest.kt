package br.com.emvlog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GtinTest {
    @Test fun eanValidos() {
        assertTrue(Gtin.valido("7894900011517", "ean_13"))
        assertTrue(Gtin.valido("4006381333931", "ean_13"))
        assertTrue(Gtin.valido("96385074", "ean_8"))
        assertTrue(Gtin.valido("036000291452", "upc_a"))
        assertTrue(Gtin.valido("17891033485236", "itf"))
    }

    @Test fun digitoErradoRejeita() {
        assertFalse(Gtin.valido("7894900011518", "ean_13"))
        assertFalse(Gtin.valido("96385075", "ean_8"))
        assertFalse(Gtin.valido("17891033485237", "itf"))
        // Code 128 com "cara" de EAN e dígito errado: rejeita (igual ao leitor web)
        assertFalse(Gtin.valido("7894900011518", "code_128"))
    }

    @Test fun tamanhoErradoRejeita() {
        assertFalse(Gtin.valido("789490001151", "ean_13"))
        assertFalse(Gtin.valido("12345", "itf"))        // pedaço de ITF
        assertFalse(Gtin.valido("AB1", "code_39"))
        assertFalse(Gtin.valido("", "code_128"))
    }

    @Test fun outrosFormatos() {
        assertTrue(Gtin.valido("123456789012345678", "code_128"))  // picking list
        assertTrue(Gtin.valido("PK000777", "code_128"))
        assertTrue(Gtin.valido("https://emv/x?y=1", "qr_code"))
    }
}

class FiltroLeituraTest {
    private val ean = "7894900011517"

    @Test fun precisaDeDuasLeiturasIguais() {
        val f = FiltroLeitura(confirmar = 2)
        assertFalse(f.receber(ean, "ean_13", 0))
        assertTrue(f.receber(ean, "ean_13", 33))
    }

    @Test fun leiturasDiferentesNaoConfirmam() {
        val f = FiltroLeitura(confirmar = 2)
        assertFalse(f.receber(ean, "ean_13", 0))
        assertFalse(f.receber("4006381333931", "ean_13", 33))
        assertFalse(f.receber(ean, "ean_13", 66))
        assertTrue(f.receber(ean, "ean_13", 99))
    }

    @Test fun janelaExpiradaRecomeca() {
        val f = FiltroLeitura(confirmar = 2, janelaMs = 500)
        assertFalse(f.receber(ean, "ean_13", 0))
        assertFalse(f.receber(ean, "ean_13", 700))
        assertTrue(f.receber(ean, "ean_13", 730))
    }

    @Test fun qrValeNaPrimeira() {
        val f = FiltroLeitura(confirmar = 2)
        assertTrue(f.receber("PICK-123", "qr_code", 0))
    }

    @Test fun mesmoCodigoParadoNaMiraNaoRepete() {
        val f = FiltroLeitura(confirmar = 2, ausenciaMs = 450)
        f.receber(ean, "ean_13", 0)
        assertTrue(f.receber(ean, "ean_13", 33))
        // continua na frente da câmera por 3 segundos (30 fps)
        var t = 66L
        while (t < 3000) { assertFalse(f.receber(ean, "ean_13", t)); t += 33 }
    }

    @Test fun recontaQuandoSaiEVolta() {
        val f = FiltroLeitura(confirmar = 2, ausenciaMs = 450)
        f.receber(ean, "ean_13", 0)
        assertTrue(f.receber(ean, "ean_13", 33))
        // tirou da mira por 600 ms e mostrou de novo: conta outra vez
        assertFalse(f.receber(ean, "ean_13", 633))
        assertTrue(f.receber(ean, "ean_13", 666))
    }

    @Test fun produtosConsecutivosDiferentes() {
        val f = FiltroLeitura(confirmar = 2)
        f.receber(ean, "ean_13", 0); assertTrue(f.receber(ean, "ean_13", 33))
        f.receber("4006381333931", "ean_13", 100); assertTrue(f.receber("4006381333931", "ean_13", 133))
        // e volta para o primeiro logo em seguida (foi tirado da mira há mais de 450 ms)
        f.receber(ean, "ean_13", 600); assertTrue(f.receber(ean, "ean_13", 633))
    }

    @Test fun invalidosSaoContados() {
        val f = FiltroLeitura()
        f.receber("7894900011518", "ean_13", 0)
        f.receber("7894900011518", "ean_13", 33)
        assertEquals(2, f.rejeitados)
    }

    @Test fun confirmarUm() {
        val f = FiltroLeitura(confirmar = 1)
        assertTrue(f.receber(ean, "ean_13", 0))
    }
}

class EstatisticasTest {
    @Test fun mediasEP95() {
        val e = Estatisticas()
        e.iniciar(0)
        for (i in 1..100) { e.quadro(20); e.leitura(i.toLong()) }
        assertEquals(50L, e.latMedia())
        assertEquals(95L, e.latP95())
        assertEquals(20L, e.procMedia())
        assertEquals(100.0, e.fps(1000), 0.001)
    }
}
