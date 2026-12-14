package com.faro.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DataWipeTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun vaciaArchivosYSubcarpetasPeroConservaLaCarpeta() {
        val root = tmp.newFolder("files")
        File(root, "track.csv").writeText("40.0,-3.0,1\n")
        File(root, "lineup.json").writeText("{}")
        File(root, "photos").mkdirs(); File(root, "photos/a.jpg").writeText("x")
        File(root, "recordings/sub").mkdirs(); File(root, "recordings/sub/r.jsonl").writeText("y")
        val n = DataWipe.clearDir(root)
        assertEquals(7, n) // 2 archivos + photos(+a.jpg) + recordings(+sub+r.jsonl)
        assertTrue(root.isDirectory)
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun carpetaInexistenteONulaNoFalla() {
        assertEquals(0, DataWipe.clearDir(File(tmp.root, "no-existe")))
        assertEquals(0, DataWipe.clearDir(null))
    }

    @Test fun unArchivoSueltoNoSeTocaComoCarpeta() {
        val f = tmp.newFile("suelto.txt")
        assertEquals(0, DataWipe.clearDir(f))
        assertTrue(f.exists())
    }

    @Test fun losTextosDicenLoImportante() {
        val borra = DataWipe.WIPED.joinToString(" ").lowercase()
        for (w in listOf("mensajes", "recorrido", "fotos", "ficha médica", "clave de gemini", "grupo")) assertTrue(w, borra.contains(w))
        val queda = DataWipe.KEPT.joinToString(" ").lowercase()
        assertTrue(queda.contains("amigos"))
        assertTrue(queda.contains("relevo"))
        assertFalse(DataWipe.KEPT.isEmpty())
    }

    @Test fun laPoliticaDeprivacidadMencionaElBorrado() {
        val pol = Legal.PRIVACY.joinToString(" ") { it.title + " " + it.body }
        assertTrue(pol.contains("Borrar todos mis datos"))
    }
}
