<p align="center">
  <img src="docs/banner.png" alt="Faro: encuentra a tu gente en el festival, sin cobertura" width="720">
</p>

<p align="center">
  <a href="https://github.com/GabrielLimardo/faro/releases/latest/download/Faro.apk">
    <img src="https://img.shields.io/badge/Descargar%20APK-Android%208%2B-00E5FF?style=for-the-badge&logo=android&logoColor=white&labelColor=0A0A12" alt="Descargar el APK para Android 8 o superior">
  </a>
</p>

<p align="center">
  <a href="https://github.com/GabrielLimardo/faro/releases/latest"><img src="https://img.shields.io/github/v/release/GabrielLimardo/faro?label=versi%C3%B3n&color=00E5FF&labelColor=0A0A12" alt="Versión"></a>
  <a href="https://github.com/GabrielLimardo/faro/releases"><img src="https://img.shields.io/github/downloads/GabrielLimardo/faro/total?label=descargas&color=00E5FF&labelColor=0A0A12" alt="Descargas"></a>
  <a href="https://github.com/GabrielLimardo/faro/actions/workflows/android.yml"><img src="https://img.shields.io/github/actions/workflow/status/GabrielLimardo/faro/android.yml?branch=main&label=tests&color=00E5FF&labelColor=0A0A12" alt="Tests"></a>
  <img src="https://img.shields.io/badge/licencia-Apache%202.0-FF2D95?labelColor=0A0A12" alt="Licencia Apache 2.0">
  <img src="https://img.shields.io/badge/anuncios-0-00E5FF?labelColor=0A0A12" alt="Sin anuncios">
  <img src="https://img.shields.io/badge/cuentas-no-00E5FF?labelColor=0A0A12" alt="Sin cuentas">
</p>

<p align="center">
  <b>Tus amigos y tú, en el mismo festival, sin una raya de cobertura.</b><br>
  Una flecha y una distancia te llevan hasta ellos. Sin cuentas · Sin anuncios · Tu ubicación solo la ve tu grupo
</p>

<p align="center">
  <a href="https://github.com/GabrielLimardo/faro/releases/latest/download/Faro.apk">Descarga directa</a> ·
  <a href="https://github.com/GabrielLimardo/faro/releases">Todas las versiones</a> ·
  <a href="#instalar">Instalar</a> ·
  <a href="#privacidad">Privacidad</a> ·
  <a href="CONTRIBUTING.md">Contribuir</a>
</p>

---

## Capturas

<p align="center">
  <img src="docs/screenshots/1_inicio.png" width="24%" alt="Inicio: tu grupo y el botón de buscar">
  <img src="docs/screenshots/2_buscar.png" width="24%" alt="Buscar: flecha, distancia y brújula">
  <img src="docs/screenshots/3_grupo.png" width="24%" alt="Grupo e invitación por QR">
  <img src="docs/screenshots/4_mensajes.png" width="24%" alt="Mensajes sin conexión">
  <br>
  <img src="docs/screenshots/5_plano.png" width="24%" alt="Plano del festival sin conexión">
  <img src="docs/screenshots/6_guia.png" width="24%" alt="Guía de puesta a punto">
  <img src="docs/screenshots/7_cerca.png" width="24%" alt="Lo más cercano: baños, agua, médico, barras">
  <img src="docs/screenshots/12_seguridad.png" width="24%" alt="Seguridad: SOS y llegué bien">
  <br>
  <img src="docs/screenshots/8_cartel_ahora.png" width="24%" alt="Cartel: qué suena ahora en cada escenario">
  <img src="docs/screenshots/9_mi_horario.png" width="24%" alt="Mi horario y choques">
  <img src="docs/screenshots/10_mas.png" width="24%" alt="Más: herramientas">
  <img src="docs/screenshots/11_gastos.png" width="24%" alt="Gastos compartidos">
</p>

(Los nombres de artistas de las capturas son ficticios.)

## Índice
- [Por qué Faro](#por-qué-faro)
- [Cómo funciona](#cómo-funciona)
- [Funciones](#funciones)
- [Instalar](#instalar)
- [Cómo empezar](#cómo-empezar)
- [Dos versiones: full y play](#dos-versiones-full-y-play)
- [Privacidad](#privacidad)
- [Preguntas frecuentes](#preguntas-frecuentes)
- [Estado del proyecto y precisión](#estado-del-proyecto-y-precisión)
- [Compilar](#compilar)
- [Contribuir y licencia](#contribuir-y-licencia)

## Por qué Faro
En un festival hay miles de móviles y casi ninguno tiene datos. Los mensajes no llegan, el mapa no carga
y «¿dónde estás?» se contesta con «delante del escenario, al lado de uno con gorro». Faro hace que los
móviles de tu grupo se hablen **directamente entre ellos** y te lleven hasta tu gente.

| | |
|---|---|
| 📡 **Funciona sin cobertura** | Bluetooth, malla entre móviles, Wi‑Fi Aware, LoRa opcional y GPS. Internet y SMS son solo un respaldo. |
| 🧭 **Flecha y distancia** | Una brújula te guía; al acercarte cambia a búsqueda fina por Bluetooth, sonido, luz y, si tu móvil lo tiene, UWB. |
| 🔋 **Poco consumo** | En reposo envía la posición cada 3–8 min. El modo Buscar es intensivo y se apaga solo a los 10 minutos. |
| 🔒 **Privado de verdad** | Sin cuentas ni servidores propios. Cada paquete va cifrado con la clave de tu grupo. |
| 🆘 **Seguridad** | SOS desde la pantalla de bloqueo, «Llegué bien», ficha médica opcional y recordatorios de agua. |
| 🎶 **Hecha para festivales** | Cartel y horarios, plano del festival, gastos compartidos, mensajes cortos y «lo más cercano». |

## Cómo funciona

Cada móvil emite su posición en **paquetes cifrados de 25 bytes**. La app usa a la vez todos los canales
que tenga disponibles y se queda con lo mejor de cada situación.

```mermaid
flowchart LR
    A["📱 Móvil de Ana<br/>GPS + sensores"] -->|"paquete cifrado<br/>25 bytes"| B{{"Canales"}}
    B --> C["Bluetooth LE"]
    B --> D["Malla<br/>hasta 4 saltos"]
    B --> E["Wi‑Fi Aware"]
    B --> F["LoRa<br/>(opcional)"]
    B --> G["Internet / SMS<br/>(respaldo)"]
    C & D & E & F & G --> H["📱 Móvil de Luis<br/>descifra y fusiona"]
    H --> I["🧭 Flecha + distancia"]
```

| Situación | Qué se usa |
|---|---|
| **Sin cobertura** | GPS de cada móvil, anuncios Bluetooth LE y malla entre móviles con Faro. Wi‑Fi Aware al buscar. Opcional: nodo LoRa Meshtastic y SMS cifrado. |
| **Con cobertura** | Además, un servidor de relevo opcional (UDP) que solo ve paquetes que no puede leer. |
| **A menos de 10 m** | Fusión de todo lo que tenga tu móvil: Bluetooth frío/caliente, pasos, barómetro, Wi‑Fi RTT, sonido, baliza de luz con la cámara y UWB (±10 cm y ángulo). |

| Capa | Alcance | Cuándo |
|---|---|---|
| GPS + paquetes de 25 bytes | ilimitado | siempre que haya posición |
| Bluetooth LE (anuncios, sin conexión) | 10–50 m | siempre, con ciclo de ahorro |
| Malla Bluetooth (otros móviles con Faro reenvían) | +50 m por salto, hasta 4 saltos | automático |
| Internet (UDP, servidor de relevo opcional) | ilimitado | con un instante de datos |
| SMS cifrado (opcional) | ilimitado | al buscar, si llevas 3 min sin oír a nadie, o al 5 % de batería |
| Bluetooth frío/caliente | últimos 10 m | cuando el GPS ya no es fiable |
| **Wi‑Fi Aware** (sin router) | 50–100 m | al buscar o con mensajes pendientes |
| **LoRa** (nodo Meshtastic 868 MHz por Bluetooth) | 1–5 km | si vinculas un nodo; máx. 30 envíos/h (límite legal UE) |
| **UWB** (banda ultraancha) | < 10 m, ±10 cm y ángulo | pantalla Buscar, si los dos móviles tienen UWB |

Más detalle técnico en [docs/ARQUITECTURA.md](docs/ARQUITECTURA.md).

## Funciones

- 🧭 **Brújula** con flecha, distancia, radar y vibración que se acelera al acercarte.
- 🔎 **Búsqueda fina:** «Gira para localizar», medir con sonido (pitidos inaudibles, precisión de centímetros), baliza de luz que tu cámara reconoce entre focos y pantallas, UWB y Wi‑Fi RTT.
- 💬 **Mensajes sin conexión:** frases rápidas más un detalle corto («Barra 3»). Se repiten hasta que tu grupo los confirma ✓✓. Votaciones rápidas.
- 📍 **Puntos y temporizadores:** guarda la tienda, el coche o un punto de encuentro.
- 🆘 **SOS** desde la pantalla de bloqueo (dos toques), alarma en todo el grupo y aviso a tus contactos de emergencia. «Llegué bien», llamada al 112 y ficha médica opcional.
- 🎶 **Cartel:** qué suena ahora en cada escenario, «Mi horario» con avisos y choques, y coincidencias con tu grupo. Importa JSON, CSV, texto pegado o una foto del cartel.
- 🗺️ **Plano del festival** calibrado con 2 puntos, 100 % sin conexión.
- 💸 **Gastos compartidos** que se sincronizan sin cobertura y calculan quién paga a quién; lista de cosas y saldo de la pulsera.
- 🚻 **Lo más cercano:** baños, agua, médico, barras, carga y salida, con la brújula.
- 📊 **Resumen** con km andados, conciertos vistos y artistas para escuchar después.
- 🧪 **Modo registro** y **asesor de compras:** graba los sensores para medir la precisión real y te dice qué comprar para mejorarla (por ejemplo, nodos LoRa).
- 🧰 **Guía de puesta a punto** con los pasos de batería para Xiaomi, Samsung, Huawei, OPPO, vivo…

## Instalar

1. En el móvil, abre **[Descargar APK](https://github.com/GabrielLimardo/faro/releases/latest/download/Faro.apk)** y abre el archivo.
2. Si Android lo pide, permite *Instalar apps desconocidas* para tu navegador y toca *Instalar*.
3. Abre Faro, escribe tu apodo y da los permisos.
4. Quita la optimización de batería cuando lo pida. En Xiaomi, Samsung y Huawei es imprescindible para que funcione con la pantalla apagada.

Requiere **Android 8 o superior**. Todas las versiones: [Releases](https://github.com/GabrielLimardo/faro/releases).
Instálala en **todos los móviles del grupo** y ábrela antes de entrar al recinto.

> [!NOTE]
> Faro aún no está en Google Play. Cuando lo esté, desinstala antes el APK de GitHub: no se actualizarán entre sí.

## Cómo empezar

1. Uno crea el grupo (**Grupo → Crear grupo**) y los demás escanean su **QR** (icono de grupo → *Escanear*). También puedes mandar la invitación por WhatsApp o Telegram; el amigo la copia y pulsa *Pegar invitación*.
2. **Reposo** (por defecto): envía la posición cada 3–8 min y escucha por Bluetooth 4 s de cada 30 s. Gasta muy poco.
3. **¿Dónde estáis?:** 10 minutos de búsqueda intensiva (GPS cada 4 s, Bluetooth continuo). Tu amigo recibe el aviso y su móvil también pasa a buscar.
4. Toca a un amigo para ver la **brújula**. En los últimos metros cambia a **frío/caliente** o a medida fina.
5. Al 5 % de batería, el móvil envía su **última posición** por todos los canales.

## Dos versiones: full y play

| | `full` (APK de GitHub) | `play` (Google Play) |
|---|---|---|
| SMS de respaldo y SOS | automáticos | se abre tu app de SMS con el texto puesto; tú pulsas enviar |
| Quitar optimización de batería | diálogo directo | abre los ajustes del sistema |
| Alarma SOS a pantalla completa | sí | solo si Android lo permite |
| Mapa de calles | OpenStreetMap | ninguno hasta configurar tu proveedor de teselas |
| `applicationId` | `com.faro.app` | `playAppId` (por defecto `com.faro.app`) |

Google Play solo concede SMS a la app de mensajes, pantalla completa a llamadas y alarmas, y restringe la
exención de batería. Por eso existe la versión `play`. El APK de esta página es la `full`.

## Privacidad

- **Sin cuentas, sin anuncios, sin analítica.** Faro no tiene servidores propios que guarden tus datos.
- Tu ubicación y tus mensajes viajan **cifrados con la clave de tu grupo** (AES‑CTR + HMAC‑SHA256). La clave se comparte en persona por QR o por la invitación que tú mandas, y no entra en las copias de seguridad.
- El identificador Bluetooth **cambia cada 15 minutos**, así que nadie puede seguirte con él.
- Los móviles que reenvían en la malla y el servidor de relevo **no pueden leer nada**.
- Quien tenga la invitación del grupo puede ver tu posición: compártela solo con gente de confianza.
- **La IA del cartel no viene incluida.** Si quieres leer un cartel con Gemini en la nube, pones tu propia clave y se queda en tu móvil. Sin clave, el texto se lee en el propio móvil.
- El SOS avisa a tus amigos y a **tus** contactos de emergencia. **No avisa a la policía ni a servicios oficiales**: para eso, el 112.
- Política completa en la app (*Ajustes → Privacidad*) y en [`Legal.kt`](app/src/main/java/com/faro/app/core/Legal.kt).

## Preguntas frecuentes

<details>
<summary><b>¿Funciona sin cobertura de verdad?</b></summary>

Sí: el GPS del móvil no necesita datos y los paquetes viajan por Bluetooth, la malla, Wi‑Fi Aware o LoRa.
Pero **no se ha probado todavía en un festival real** (ver [Estado del proyecto](#estado-del-proyecto-y-precisión)).
</details>

<details>
<summary><b>¿Hace falta que todos tengan Faro?</b></summary>

Sí, en los móviles de todo el grupo. Otros móviles con Faro (aunque sean de desconocidos) ayudan a reenviar
paquetes cifrados que no pueden leer.
</details>

<details>
<summary><b>¿Hay versión para iPhone?</b></summary>

No. Es una de las limitaciones más importantes: un grupo con algún iPhone no puede usarla completa.
</details>

<details>
<summary><b>No me llegan las posiciones con la pantalla apagada</b></summary>

Casi siempre es la optimización de batería del fabricante. Abre *Más → Guía de puesta a punto* y sigue los
pasos de tu marca.
</details>

<details>
<summary><b>¿Qué pasa con el SMS?</b></summary>

Es opcional y solo en la versión `full`: al buscar, si llevas 3 minutos sin oír a nadie, o al 5 % de batería.
Pueden aplicarse los costes de SMS de tu operador.
</details>

<details>
<summary><b>¿Y el mapa de calles?</b></summary>

El APK `full` usa OpenStreetMap solo para ti. La política de OSM no permite que una app distribuida use su
servidor, así que `play` no lo incluye hasta que pongas tu propio proveedor.
</details>

## Estado del proyecto y precisión

> [!IMPORTANT]
> **Faro nunca se ha probado en un festival real.** Las cifras de abajo salen de un simulador con errores
> sacados de la literatura, que pasa por el código real de la app, y de un único registro GNSS público. La
> precisión real se mide con el **modo registro** en el móvil y se compara con el simulador.

Simulación de búsquedas de 5 minutos (30 por casilla; `app/src/test/.../sim/FestivalSim.kt`):

| Zona | Solo GPS (1.x) | Gama media | Gama alta |
|---|---|---|---|
| Campo abierto de noche | 100 % · 142 s | 100 % · 128 s | 100 % · 125 s |
| Delante del escenario | 30 % | 90 % · 182 s | 100 % · 150 s |
| Entre barras y torres | 43 % | 80 % · 152 s | 97 % · 141 s |
| Acampada | 100 % · 153 s | 100 % · 146 s | 100 % · 142 s |

(% encontrados en 5 min · mediana del tiempo.) Error simulado de posición a unos 10 m: solo GPS 8,4 m;
GPS + Bluetooth + pasos 3,5 m; Wi‑Fi RTT + pasos 1,4 m; sonido + pasos 0,4 m; UWB con ángulo 0,3 m.

Limitaciones conocidas:
- UWB, Wi‑Fi Aware y LoRa dependen de hardware real; los tests cubren el protocolo y la lógica, no la radio.
- UWB solo funciona entre dos móviles con UWB, y el ángulo solo en modelos con varias antenas.
- No hay versión de iPhone.
- La clave del grupo es una sola y fija: no se puede expulsar a un miembro sin crear un grupo nuevo.
- El emulador no simula Bluetooth real entre multitudes. **Si pruebas Faro en un festival, graba con el modo registro y cuéntanoslo en un [issue](https://github.com/GabrielLimardo/faro/issues).**

## Compilar

Necesitas JDK 17 o superior y el Android SDK (API 36). Android Studio lo trae todo.

```bash
./gradlew testFullDebugUnitTest testPlayDebugUnitTest   # tests de ambas versiones
./gradlew assembleFullDebug                              # APK de pruebas
./gradlew assembleFullRelease                            # APK de publicación
./gradlew bundlePlayRelease                              # AAB para Google Play
```

Para firmar una versión de publicación crea un `keystore.properties` con **tu propia clave**
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). El `.gitignore` ya lo excluye, igual que `*.jks`:
**nunca lo subas al repositorio**.

### Servidor de relevo (opcional)

`relay/faro_relay.py` es un servidor UDP en Python 3 sin dependencias que pasa paquetes cifrados entre
móviles cuando hay un instante de datos:

```bash
python3 relay/faro_relay.py --port 47070
```

Pon la IP y el puerto en *Ajustes → Internet* en todos los móviles. Sin servidor, Faro funciona igual con
Bluetooth, la malla y SMS. No lo expongas públicamente sin un límite de peticiones por IP.

## Contribuir y licencia

Los *issues* y *pull requests* son bienvenidos: lee [CONTRIBUTING.md](CONTRIBUTING.md). Para probar la
precisión sin ir a un festival usa el simulador (`FestivalSim`) y el modo registro. Para vulnerabilidades,
[SECURITY.md](SECURITY.md). Historial de versiones en [CHANGELOG.md](CHANGELOG.md).

**Antes de publicar tu propia versión:** cambia el nombre y el `applicationId` («FARO» es marca de FARO
Technologies; este proyecto no tiene relación con esa empresa), y rellena `RESPONSABLE` y `CONTACTO` en
`core/Legal.kt`. Guía de Google Play en [store/GOOGLE_PLAY.md](store/GOOGLE_PLAY.md).

Licencia [Apache 2.0](LICENSE). Los datos de prueba GNSS de `app/src/test/resources/gnss/` son del proyecto
[gps-measurement-tools](https://github.com/google/gps-measurement-tools) de Google, con su propia licencia.
