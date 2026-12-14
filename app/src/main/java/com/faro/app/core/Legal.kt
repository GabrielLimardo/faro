package com.faro.app.core

/**
 * Textos legales. La misma política se publica en la web (store/privacy.html) para la ficha
 * de Google Play. Antes de publicar, rellena RESPONSABLE y CONTACTO.
 */
object Legal {
    const val RESPONSABLE = "NimboLabs"
    const val CONTACTO = "nimbolabs.apps@gmail.com"
    const val UPDATED = "11 de diciembre de 2026"

    /** Divulgación destacada que se enseña antes de pedir permisos (requisito de Google Play). */
    const val DISCLOSURE =
        "Faro recoge tu ubicación precisa para compartirla, cifrada, solo con las personas de tu grupo y para calcular " +
            "hacia dónde están. Lo hace también cuando la app está cerrada o no la estás usando, mientras Faro esté activo " +
            "(verás siempre su notificación y puedes pararlo cuando quieras). No se envía a ningún servidor del desarrollador " +
            "ni se usa para publicidad.\n" +
            "Bluetooth y Wi‑Fi sirven para hablar con los móviles de tu grupo que están cerca; las notificaciones, para avisos y SOS. " +
            "Cámara, micrófono y sensores de movimiento solo se usan cuando tú pulsas la baliza de luz, «Medir con sonido» o la búsqueda fina."

    data class Section(val title: String, val body: String)

    val PRIVACY: List<Section> = listOf(
        Section("Quién es responsable", "$RESPONSABLE (en adelante, «el desarrollador»). Contacto: $CONTACTO."),
        Section("Resumen",
            "Faro no tiene cuentas de usuario ni servidores propios que guarden tus datos. Tu ubicación y tus mensajes " +
                "viajan cifrados con una clave que solo tiene tu grupo, así que solo los pueden leer los miembros de tu grupo, que tienen la clave. " +
                "No hay publicidad, ni analítica, ni venta de datos."),
        Section("Qué datos trata la app y para qué",
            "• Ubicación precisa y movimiento (GPS, pasos, brújula, barómetro): para compartir tu posición con tu grupo y calcular dónde está cada uno, también con la app en segundo plano mientras Faro está activo.\n" +
                "• Señales de radio (Bluetooth, Wi‑Fi Aware, Wi‑Fi RTT, UWB): para hablar con los móviles cercanos de tu grupo y medir la distancia. Los móviles de alrededor pueden recibir los paquetes, pero cifrados e ilegibles; los identificadores cambian cada 15 minutos.\n" +
                "• Micrófono y altavoz: solo durante «Medir con sonido» (unos segundos). El audio se procesa en el móvil y no se guarda.\n" +
                "• Cámara: solo para escanear el QR de invitación, leer la foto de un cartel o buscar la baliza de luz. Las imágenes se procesan en el móvil y no se guardan salvo la foto del cartel que tú eliges.\n" +
                "• Recorrido a pie: para contar los kilómetros que andas, la app guarda en tu móvil los puntos de tu recorrido (latitud, longitud y hora). No sale del móvil.\n" +
                "• Lo que tú escribes: apodo, mensajes, gastos, encuestas, lista y contactos de emergencia. Se guardan en tu móvil y se comparten cifrados con tu grupo (salvo los contactos de emergencia, que no salen de tu móvil).\n" +
                "• Ficha médica (opcional): solo en tu móvil. Si activas mostrarla en la pantalla de bloqueo, cualquiera que coja tu móvil podrá verla, como en una pulsera médica."),
        Section("Con quién se comparte",
            "• Con los miembros de tu grupo (los que tienen tu invitación). Comparte la invitación solo con gente de confianza.\n" +
                "• SOS: con tus contactos de emergencia, por SMS desde tu app de mensajes, cuando tú lo activas.\n" +
                "• Servidor de relevo (opcional): si configuras uno, se usa para pasar paquetes cifrados cuando hay internet. Ese servidor ve tu dirección IP y paquetes que no puede leer.\n" +
                "• Nodos LoRa (opcional): si emparejas uno, los paquetes cifrados se envían por radio LoRa.\n" +
                "• Proveedor de mapas: al ver el mapa de calles, el móvil pide las imágenes del mapa a ese servidor, que ve tu dirección IP y la zona que miras.\n" +
                "• Lectura del cartel: el reconocimiento se hace en el móvil (Google ML Kit / Gemini Nano). Solo si tú pones tu propia clave de Gemini, la foto del cartel se envía a Google para leerla, con las condiciones de Google.\n" +
                "• Nadie más. No vendemos ni cedemos datos."),
        Section("Modo registro",
            "Si lo activas, la app graba en tu móvil un archivo con las medidas de los sensores y tus ubicaciones para mejorar la precisión. " +
                "No sale del móvil salvo que tú lo compartas. Puedes borrarlo cuando quieras."),
        Section("Cuánto tiempo se guardan",
            "Todo se guarda en tu móvil hasta que lo borras o desinstalas la app. Al «Salir del grupo» se olvidan la clave del grupo y las posiciones de tus amigos. Para borrar todo lo demás (mensajes, recorrido, fotos, grabaciones, ficha médica, contactos de emergencia, gastos y ajustes) usa Ajustes → «Borrar todos mis datos». " +
                "No se hacen copias en la nube (la copia de seguridad de Android está desactivada para Faro)."),
        Section("Tus derechos",
            "Como no tenemos tus datos en ningún servidor, puedes ejercer el control directamente desde la app: «Salir del grupo» y «Borrar todos mis datos» (Ajustes), o desinstalar. Lo que tus amigos ya recibieron mientras estabas en el grupo está en sus móviles y no podemos borrarlo. " +
                "Para cualquier duda o para ejercer tus derechos (acceso, rectificación, supresión, oposición, limitación y portabilidad), escribe a $CONTACTO. " +
                "Puedes reclamar ante la Agencia Española de Protección de Datos (aepd.es)."),
        Section("Menores", "Faro está pensada para mayores de 16 años. Si eres menor, úsala con permiso de tu madre, padre o tutor."),
        Section("Cambios", "Si esta política cambia, lo verás en la app y en esta página. Última actualización: $UPDATED."),
    )
}
