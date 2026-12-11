package com.faro.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class LineupParserTest {
    private val fri = LocalDate.of(2026, 7, 10)

    @Test fun afterMidnightBelongsToSameFestivalNight() {
        val a = LineupParser.make("Bicep", "Carpa", fri, LocalTime.of(1, 30), LocalTime.of(3, 0))
        assertEquals(LocalDateTime.of(2026, 7, 11, 1, 30), a.start)
        assertEquals(fri, a.day)
        val b = LineupParser.make("X", "Norte", fri, LocalTime.of(23, 30), LocalTime.of(1, 0))
        assertEquals(LocalDateTime.of(2026, 7, 11, 1, 0), b.end)
    }

    @Test fun parsesFreeTextFromPosterOrOcr() {
        val text = """
            MAD COOL 2026
            VIERNES 10/07/2026
            Escenario Norte
            20:00-21:15 Amaia
            22:00 – 23:30 Arctic Monkeys @ Principal
            01:15 Bicep · Carpa
            SÁBADO 11 julio
            21h30 Rosalía
        """.trimIndent()
        val l = LineupParser.parse(text, 2026)!!
        assertEquals("MAD COOL 2026", l.festival)
        assertEquals(4, l.acts.size)
        val amaia = l.acts.first { it.artist == "Amaia" }
        assertEquals("Escenario Norte", amaia.stage)
        assertEquals(LocalTime.of(21, 15), amaia.end.toLocalTime())
        val am = l.acts.first { it.artist == "Arctic Monkeys" }
        assertEquals("Principal", am.stage)
        val bicep = l.acts.first { it.artist == "Bicep" }
        assertEquals("Carpa", bicep.stage)
        assertEquals(LocalDateTime.of(2026, 7, 11, 1, 15), bicep.start)
        val ros = l.acts.first { it.artist == "Rosalía" }
        assertEquals(LocalDate.of(2026, 7, 11), ros.day)
        assertEquals(LocalTime.of(21, 30), ros.start.toLocalTime())
    }

    @Test fun parsesCsv() {
        val csv = "10/07/2026;20:00;21:00;Norte;Amaia\n10/07/2026;21:30;23:00;Principal;The Strokes"
        val l = LineupParser.parse(csv)!!
        assertEquals(2, l.acts.size)
        assertEquals("The Strokes", l.acts[1].artist)
    }

    @Test fun jsonRoundTripKeepsIdsAndPois() {
        val l = LineupParser.sample(fri).copy(pois = listOf(Poi("p", PoiType.WATER, "Fuente", 40.0, -3.0)))
        val back = LineupParser.fromJson(LineupParser.toJson(l))
        assertEquals(l.acts.map { it.id }, back.acts.map { it.id })
        assertEquals(PoiType.WATER, back.pois.single().type)
        assertEquals(l.festival, back.festival)
    }

    @Test fun actIdIgnoresAccentsAndCase() {
        assertEquals(Act.actId(fri, "Escenario Norte", "Rosalía"), Act.actId(fri, "escenario  norte ", "ROSALIA"))
        assertFalse(Act.actId(fri, "Norte", "Rosalía") == Act.actId(fri.plusDays(1), "Norte", "Rosalía"))
    }

    @Test fun garbageIsRejected() {
        assertNull(LineupParser.parse("hola qué tal"))
        assertNull(LineupParser.parse("{roto"))
    }

    @Test fun poiAliases() {
        assertEquals(PoiType.WC, PoiType.parse("Baños"))
        assertEquals(PoiType.MEDICAL, PoiType.parse("enfermería"))
        assertEquals(PoiType.OTHER, PoiType.parse("??"))
    }
}

class ScheduleTest {
    private val fri = LocalDate.of(2026, 7, 10)
    private val l = LineupParser.sample(fri)

    @Test fun nowAndNextPerStage() {
        val t = LocalDateTime.of(2026, 7, 10, 21, 0)
        val nn = l.nowAndNext(t)
        assertEquals(3, nn.size)
        val principal = nn.first { it.first == "Principal" }
        assertNotNull(principal.second)
        assertTrue(principal.second!!.isOnAt(t))
        assertTrue(principal.third!!.start.isAfter(t))
    }

    @Test fun detectsClashes() {
        val day = l.acts.filter { it.day == fri }
        val a = day.first { it.stage == "Principal" && it.start.hour == 22 }
        val b = day.first { it.stage == "Norte" && it.start.hour == 23 }
        val c = day.first { it.stage == "Principal" && it.start.hour == 19 }
        val clashes = l.clashes(setOf(a.id, b.id, c.id))
        assertEquals(1, clashes.size)
        assertTrue(clashes[0].toList().containsAll(listOf(a, b)))
    }

    @Test fun untilFormatting() {
        val t = LocalDateTime.of(2026, 7, 10, 20, 0)
        assertEquals("en 25 min", untilText(t, t.plusMinutes(25)))
        assertEquals("en 2 h 05", untilText(t, t.plusMinutes(125)))
        assertEquals("ya", untilText(t, t))
    }
}

class PlacesAndMoneyTest {
    @Test fun nearestOfType() {
        val list = listOf(
            Places.Target("1", "WC A", "🚻", 40.0010, -3.0, PoiType.WC),
            Places.Target("2", "WC B", "🚻", 40.0002, -3.0, PoiType.WC),
            Places.Target("3", "Agua", "💧", 40.0001, -3.0, PoiType.WATER),
        )
        val (t, d) = Places.nearest(list, PoiType.WC, 40.0, -3.0)!!
        assertEquals("2", t.id)
        assertEquals(22.0, d, 1.0)
        assertNull(Places.nearest(list, PoiType.MEDICAL, 40.0, -3.0))
    }

    @Test fun balancesAndSettleUp() {
        val e = listOf(
            Expense("a", 1, 9000, "Gasolina", setOf(1, 2, 3), 0),
            Expense("b", 2, 3000, "Cervezas", setOf(1, 2, 3), 0),
        )
        val b = Expenses.balances(e)
        assertEquals(0L, b.values.sum())
        assertEquals(5000L, b[1]); assertEquals(-1000L, b[2]); assertEquals(-4000L, b[3])
        val t = Expenses.settle(b)
        assertEquals(2, t.size)
        assertTrue(t.all { it.to == 1 })
        assertEquals(5000L, t.sumOf { it.cents })
    }

    @Test fun oddCentsAreNotLost() {
        val b = Expenses.balances(listOf(Expense("a", 1, 1000, "x", setOf(1, 2, 3), 0)))
        assertEquals(0L, b.values.sum())
    }

    @Test fun amountParsing() {
        assertEquals(1250L, Expenses.parseAmount("12,50 €"))
        assertEquals(800L, Expenses.parseAmount("8"))
        assertNull(Expenses.parseAmount("-3"))
        assertNull(Expenses.parseAmount("abc"))
        assertEquals("12,50 €", Expenses.format(1250))
    }
}

class SystemMsgTest {
    @Test fun allFitIn13BytesAndRoundTrip() {
        val e = SystemMsg.expense(123456, 4, "Gasolina del viaje")
        assertEquals(13, e.size)
        val ex = SystemMsg.readExpense(e)
        assertEquals(123456L, ex.cents); assertEquals(4, ex.parts); assertTrue("Gasolina del viaje".startsWith(ex.desc))
        val (ref, ids) = SystemMsg.readExpenseParts(SystemMsg.expenseParts(513, listOf(7, 200, 33)))
        assertEquals(513, ref); assertEquals(listOf(7, 200, 33), ids)
        assertEquals(65535, SystemMsg.readRef(SystemMsg.expenseDel(65535)))
        val p = SystemMsg.poll(7, "Norte", "Carpa")
        assertEquals(Triple(7, "Norte", "Carpa"), SystemMsg.readPoll(p))
        assertEquals(Triple(9, -5, 77), SystemMsg.readPollActs(SystemMsg.pollActs(9, -5, 77)))
        assertEquals(Triple(3, 4, 1), SystemMsg.readVote(SystemMsg.vote(3, 4, 1)))
        val (la, lo) = SystemMsg.readPosition(SystemMsg.position(40.4241234, -3.6849876))!!
        assertEquals(40.4241234, la, 1e-7); assertEquals(-3.6849876, lo, 1e-7)
        assertNull(SystemMsg.readPosition(ByteArray(13)))
    }

    @Test fun travelsAsTextPacket() {
        val s = PacketSealer(GroupKeys(ByteArray(32) { 2 })) { 1_800_000_000L }
        val raw = s.seal(4, PacketKind.TEXT, 3, TextPayload.encodeRaw(SystemMsg.SOS, SystemMsg.position(40.0, -3.0)))
        val o = s.open(raw)!!
        val (code, _) = TextPayload.decode(o.payload)
        assertEquals(SystemMsg.SOS, code)
        assertEquals(40.0, SystemMsg.readPosition(TextPayload.raw(o.payload))!!.first, 1e-7)
    }
}

class TrackTest {
    @Test fun walkedDistanceIgnoresJitterAndJumps() {
        val pts = listOf(
            Triple(40.0, -3.0, 0L),
            Triple(40.00002, -3.0, 10L),         // 2 m: ruido
            Triple(40.0009, -3.0, 120L),         // ~100 m en 2 min: andando
            Triple(40.05, -3.0, 130L),           // salto imposible
            Triple(40.0018, -3.0, 240L),         // +100 m
        )
        assertEquals(200.0, Track.walkedMeters(pts), 5.0)
    }
}
