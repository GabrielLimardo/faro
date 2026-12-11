package com.faro.app.core

/**
 * Asesor de compras. Las mejoras salen del simulador de festival (AdvisorSimTest: 40
 * búsquedas por casilla, mismas personas y mismo azar, solo cambia el aparato) y los
 * precios y precisiones de fichas técnicas y tiendas (noviembre de 2026). Cada cifra dice
 * cómo de fiable es: no es lo mismo una cosa medida que un supuesto razonable.
 */
object Advisor {
    /** (encontrados en 5 min %, mediana en s). Escenarios: escenario, estructuras, lejos sin cobertura (15 min). */
    data class Result(val stage: Pair<Int, Int>, val structures: Pair<Int, Int>, val far: Pair<Int, Int>)

    enum class Confidence(val label: String) {
        HIGH("Dato sólido"), MEDIUM("Dato razonable"), LOW("Supuesto: confírmalo con el modo registro"),
    }

    enum class Needs { NOTHING, BOTH, ONE }

    data class Item(
        val id: String,
        val emoji: String,
        val name: String,
        val price: String,
        val what: String,
        val how: String,
        val result: Result,
        val confidence: Confidence,
        val why: String,
        val needs: Needs = Needs.BOTH,
    )

    /** Sin comprar nada (Faro 3.1 en dos móviles de gama media). */
    val BASELINE = Result(90 to 186, 88 to 189, 43 to 900)

    val ITEMS = listOf(
        Item(
            "lora", "📡", "Dos nodos LoRa Meshtastic (Heltec V3 o similar)", "≈ 22–25 € cada uno",
            "Os manda la posición cada ~30 s a 1–2 km sin datos ni cobertura.",
            "Ajustes → LoRa: empareja el nodo por Bluetooth. Cada uno lleva el suyo (en el bolsillo o colgado de la mochila).",
            Result(88 to 191, 90 to 194, 100 to 812), Confidence.HIGH,
            "Cuando estáis lejos y no hay datos, lo que falla no es la precisión: es que no te llega dónde está. Con LoRa pasa del 43 % al 100 % (el tiempo es el de ir andando 400–700 m). Cerca no aporta nada.",
        ),
        Item(
            "selfie", "🤳", "Palo selfie", "≈ 10 €",
            "Sube la baliza de luz por encima de las cabezas.",
            "Pon la baliza (luz codificada) y levanta el palo: la cámara del otro la ve desde más lejos y con más gente en medio.",
            Result(90 to 178, 90 to 180, 43 to 900), Confidence.MEDIUM,
            "Mejora poco el tiempo (la baliza ya se ve bien con el brazo estirado), pero baja el error de 10 a 7 m delante del escenario. Barato, así que compensa.",
            needs = Needs.ONE,
        ),
        Item(
            "gnss", "🛰️", "Receptor GPS externo por Bluetooth (p. ej. Garmin GLO 2)", "≈ 100–120 $ cada uno",
            "Antena mejor y en el hombro o la gorra, lejos del cuerpo que tapa los satélites.",
            "Se conecta con una app de \"ubicación simulada\" (opciones de desarrollador) y Faro la usa como GPS del móvil. El GNSS diferencial de Faro no lo usa.",
            Result(95 to 183, 100 to 148, 43 to 900), Confidence.LOW,
            "Ficha técnica: ~3 m (como un buen móvil a cielo abierto). La mejora del simulador supone que entre la gente su error es la mitad que el del móvil (no lo tapa el cuerpo). No hay estudios que lo midan en festivales: grábalo con el modo registro antes de comprar dos.",
        ),
        Item(
            "phones", "📱", "Móviles con UWB y Wi‑Fi RTT (Pixel Pro, Galaxy Ultra…)", "Gama alta",
            "Distancia al centímetro (UWB) o al metro (RTT) y flecha por radio a menos de 10–12 m.",
            "Faro lo usa solo si LOS DOS móviles lo tienen. Ojo: el Pixel 10 normal y el Galaxy S25 no tienen UWB.",
            Result(100 to 176, 93 to 173, 35 to 900), Confidence.MEDIUM,
            "Es lo que más baja el error cerca (10 → 4,5 m delante del escenario), pero no compensa comprarlos solo para esto. Lejos no ayuda: ahí hace falta LoRa.",
        ),
    )

    /** Consejos gratis (sin cifra del simulador cuando no la hay). */
    val FREE_TIPS = listOf(
        "💡 Usa la baliza de luz: en el simulador es lo que más ayuda con móviles normales (delante del escenario, 50 % → 87 % encontrados).",
        "🤝 Al entrar al festival juntos, pulsad «¡Lo encontré!»: calibra la pareja de móviles (Bluetooth, Wi‑Fi y barómetro).",
        "👖 El móvil en un bolsillo exterior o en la mano, no en el interior: el cuerpo resta unos 8 dB de Bluetooth.",
        "🔋 Lleva una batería externa: la búsqueda fina gasta mucho más que el reposo (mídelo con el modo registro).",
        "📍 Quedad un punto de encuentro de reserva: ningún aparato vence a «a las 2 en la torre de sonido».",
    )

    /** Lo que tiene tu móvil, para ordenar los consejos. */
    data class Phone(val uwb: Boolean, val rtt: Boolean, val aware: Boolean, val baro: Boolean, val gyro: Boolean, val l5: Boolean?, val carrier: Boolean?)

    /** Ordena: lo que ya tienes va al final; lo que más ayuda primero. */
    fun ranked(p: Phone): List<Pair<Item, String?>> = ITEMS.map { item ->
        val note = when (item.id) {
            "phones" -> if (p.uwb && p.rtt) "Tu móvil ya tiene UWB y Wi‑Fi RTT: solo falta que tu amigo también."
                else if (p.rtt) "Tu móvil tiene Wi‑Fi RTT pero no UWB."
                else null
            "gnss" -> if (p.l5 == true) "Tu móvil ya tiene doble frecuencia (L5): un receptor externo aporta menos." else null
            else -> null
        }
        item to note
    }.sortedBy { (item, note) -> (if (note?.startsWith("Tu móvil ya") == true) 10 else 0) + ITEMS.indexOf(item) }
}
