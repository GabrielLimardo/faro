# Historial de cambios

Resumen de lo que trajo cada versión. La versión actual es la 3.3.0 (versionCode 8). Las cifras de precisión de estas notas salen de simulaciones, no de pruebas de campo.

## 3.2 (modo registro y asesor de compras)

- **Modo registro** (Más → Modo registro): graba en un archivo JSONL todo lo que entra al filtro de
  posición (GPS, pasos, barómetro, Bluetooth, GNSS bruto, RTT/UWB/sonido/luz, mensajes del amigo), lo
  que estima la app cada segundo, la batería y las **marcas de distancia real** («Juntos», 5/10/20/40 m,
  «Lo veo»). Las marcas también salen en la pantalla de buscar mientras se graba. Incluye el protocolo
  de una prueba de 30 minutos. Mientras graba enciende todos los sensores. Ocupa ~15–20 MB por hora.
- **Reproducción exacta**: `Recording.replay()` vuelve a pasar la grabación por el código real.
  Deja los archivos en `app/src/test/resources/recordings/` y ejecuta
  `./gradlew testDebugUnitTest --tests '*ReplayTest*'`: compara lo que estimaba la app con las marcas.
  Probado: una búsqueda simulada grabada y reproducida da estimaciones idénticas.
- **¿Qué comprar?** (Más): mira qué tiene tu móvil (UWB, RTT, Aware, barómetro, giroscopio, L5, fase)
  y ordena las compras por lo que aportan, con cifras del simulador (40 búsquedas por zona) y lo
  fiable que es cada dato:

| Compra | Precio aprox. | Escenario | Estructuras | Lejos sin cobertura |
|---|---|---|---|---|
| Nada (gama media) | — | 90 % | 88 % | 43 % |
| 2 nodos LoRa Meshtastic | 22–25 € c/u | 88 % | 90 % | **100 %** |
| Palo selfie | ~10 € | 90 % (error 10→7 m) | 90 % | 43 % |
| 2 GPS externos (supuesto) | 100–120 $ c/u | 95 % | **100 %** | 43 % |
| 2 móviles UWB + RTT | gama alta | **100 %** | 93 % | 35 % |

## 3.1 (precisión y banco de pruebas)

- **Baliza de luz codificada**: el amigo levanta el móvil y su pantalla (y, si quiere, la linterna)
  parpadea con una secuencia pseudoaleatoria de 15 chips de 350 ms (≤ 1,5 destellos/s, por debajo del
  límite de fotosensibilidad). Tu cámara, estabilizada con el giroscopio, correlaciona cada zona de la
  imagen y marca con un círculo dónde está, ignorando focos, estrobos y pantallas LED. Botón
  «💡 Buscar su luz con la cámara»; al amigo le llega un aviso para encenderla.
- **GNSS suavizado con la fase** (filtro de Hatch con detección de saltos de ciclo y de reloj) o con
  el Doppler si el móvil no da fase, y **segunda frecuencia L5/E5a** en móviles que la tienen.
  La doble diferencia solo se usa con suavizado por fase y como mucho una vez cada 4 s.
- **Calibración automática por pareja**: al pulsar «¡Lo encontré!» (o cuando UWB/sonido dan una
  distancia muy precisa) se aprende el RSSI a 1 m y el sesgo del Wi‑Fi RTT de esos dos móviles.
- **Módulo Ranging de Android 16** (Bluetooth Channel Sounding, UWB, RTT): negociación por nuestro
  canal cifrado. Experimental: solo en móviles recientes que lo soporten.
- Correcciones que destapó el simulador: RSSI asimétrico (los cuerpos solo restan señal), GPS en el
  filtro cada 8 s (sus errores son lentos), flecha del GPS cuando la fusión no aporta nada mejor.

### Validación sin pruebas de campo

1. **Datos reales de un móvil** (registro público de Google, Nexus en un punto medido):
   posición GPS con nuestras pseudodistancias 5,1 m de mediana (bruto) → 2,1 m (suavizado);
   doble diferencia «línea de base cero» 7,3 m → 1,4 m.
2. **Simulador de festival** (`app/src/test/.../sim/FestivalSim.kt`): 4 zonas, 30 búsquedas por
   casilla; cada sensor con parámetros publicados y todo pasando por el código real de la app.

| Zona | 1.x solo GPS | 3.1 gama media | 3.1 gama alta |
|---|---|---|---|
| Campo abierto de noche | 100 % · 142 s | 100 % · 128 s | 100 % · 125 s |
| Delante del escenario | 30 % | 90 % · 182 s | 100 % · 150 s |
| Entre barras y torres | 43 % | 80 % · 152 s | 97 % · 141 s |
| Acampada | 100 % · 153 s | 100 % · 146 s | 100 % · 142 s |

(% encontrados en 5 min · mediana del tiempo). Lo que más aporta en gama media es la baliza de luz;
en gama alta, Wi‑Fi RTT + UWB. El GNSS diferencial apenas cambia el tiempo hasta encontrarse.

## 3.0 (posicionamiento de precisión)

Fusión de **todas** las señales del móvil en un filtro de partículas por amigo (`core/Fusion.kt`).
Precisión simulada con errores realistas (pruebas en `PositioningSimTest`):

| Señales | Error |
|---|---|
| Solo GPS (a 10 m) | 8,4 m |
| GPS + Bluetooth + pasos | 3,5 m |
| Wi‑Fi RTT + pasos | 1,4 m |
| GNSS diferencial acumulado 15 s | 3,0 m |
| Sonido (BeepBeep) + pasos | 0,4 m |
| UWB + ángulo | 0,3 m |

- **Dirección sin brújula:** al caminar, las distancias medidas desde varios puntos triangulan al amigo (tus pasos + los suyos se comparten).
- **GNSS diferencial:** se comparten las medidas brutas de los satélites, que anulan los errores comunes. Solo dentro de 300 m.
- **Wi‑Fi RTT entre móviles** (Wi‑Fi Aware, 802.11mc), si los dos lo soportan.
- **Medir con sonido** (Peng et al., SenSys 2007): pitidos de 17,5 a 20,5 kHz con doble sentido, precisión de centímetros a menos de 10–15 m.
- **Barómetro:** diferencia de altura (gradas, plataformas). Se calibra solo cuando estáis juntos.
- **SOS:**
  - Desde la pantalla bloqueada: en la notificación, «🆘 SOS» y después «CONFIRMAR». También con el mosaico «SOS Faro» de los ajustes rápidos (dos toques).
  - Envía SMS a los **contactos de emergencia** con un enlace de Google Maps y actualizaciones cada 2 min durante 90 min.
- **Gastos:**
  - Eliges los participantes.
  - Al borrar un gasto se borra en todos los móviles.
  - «Ya pagué».
- **Cartel desde foto:**
  - Usa Gemini Nano en el móvil si existe.
  - Si no, Gemini en la nube con tu clave gratuita.
  - Si no, el lector de texto, que se descarga al usarlo por primera vez.
  - Nada viene incluido en el APK.

## 2.0 (todo lo de festival)

- **Cartel** (pestaña Cartel), para usar sin conexión:
  - **Ahora en cada escenario.**
  - **Mi horario:** avisos X minutos antes de cada concierto y choques de horario, con un botón para que el grupo vote cuál ver.
  - **Grupo:** dónde coincidís.
  - **Importar:** archivo JSON o CSV, texto pegado, o foto del cartel (lectura de texto).
  - **Compartir:** se manda el cartel al grupo por WhatsApp y se abre con Faro.
- **"Aviso que voy"** a un concierto, en un toque.
- **Lo más cercano:** baños, agua, médico, barras, carga, salida… y te lleva con la brújula.
- **Seguridad:**
  - **SOS** (mantener pulsado 2 s): alarma en todo el grupo, que pasa a modo Buscar, más SMS inmediato.
  - **"Llegué bien"** y **llamada al 112**.
  - **Ficha médica** (opcional en la pantalla de bloqueo).
  - **Recordatorios de agua y crema solar.**
- **Gastos compartidos** que se sincronizan sin cobertura y calculan quién paga a quién; **lista de cosas** con un responsable para cada una; **saldo de la pulsera** cashless.
- **Votaciones rápidas** en Mensajes.
- **Fotos con ubicación** y **recorrido** en el mapa; **resumen** con km andados, conciertos vistos y artistas para escuchar en Spotify.

### Formato del cartel

Texto (también sirve lo que se lea de una foto):

```
MAD COOL 2026
Viernes 10/07/2026
22:00-23:30 Arctic Monkeys @ Principal
01:15 Bicep @ Carpa
```

CSV: `día;inicio;fin;escenario;artista`.

## 1.2 (brújula)

- **Brújula correcta con el móvil de pie.** Antes solo era fiable con el móvil tumbado.
- **Radar "lo que tienes delante, arriba":** gira con el móvil.
- **Halo de error GPS** en cada amigo. A pocos metros, Faro ya no muestra una flecha falsa: lo explica y ofrece **"Gira para localizar"**, que encuentra la dirección por Bluetooth usando la sombra de tu cuerpo.
- **Posición más estable estando quieto** (media de varias lecturas) y siempre fresca al buscar.

## 1.1

- **Mensajes sin conexión**: frases rápidas ("Estoy en la barra", "Voy hacia ti"…) más un detalle de 13 caracteres ("Barra 3"). Viajan por todos los canales y se repiten hasta que tu grupo confirma ✓✓.
- **Invitar por enlace**: Grupo → "Enviar invitación" (WhatsApp, Telegram, SMS…). El amigo copia el mensaje y pulsa "Pegar", o lo comparte directamente a Faro.
- **Compartir mi ubicación**: genera un enlace de Google Maps para quien no tenga Faro.
- **Mapa**:
  - OpenStreetMap: se guarda lo que ves con datos.
  - Plano oficial del festival: una foto calibrada con 2 puntos, 100 % offline.
- **Guía de puesta a punto**: estado de cada permiso, batería sin restricciones y pasos concretos para Xiaomi, Samsung, Huawei, OPPO, vivo…
- **UWB**: flecha y distancia exactas en los últimos metros (Pixel 6 Pro o posterior Pro, Galaxy S21+/Ultra o posterior, Fold…).
- **Wi‑Fi Aware y puente LoRa** (Ajustes → Radios extra).

