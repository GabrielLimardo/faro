# Arquitectura de Faro

Guía para quien quiera entender o ampliar el código. Paquete `com.faro.app`, Kotlin + Jetpack Compose, minSdk 26, targetSdk/compileSdk 36.

## 1. Capas de localización (la app elige la mejor disponible)
GPS + paquetes de 25 bytes · Bluetooth LE sin conexión (ciclo de ahorro) · malla Bluetooth (hasta 4 saltos) · Internet UDP con servidor de relevo opcional (`relay/`) · SMS cifrado opcional · Bluetooth frío/caliente (últimos 10 m) · Wi‑Fi Aware · LoRa vía nodo Meshtastic (máx. 30 envíos/h, límite UE 868 MHz) · UWB (±10 cm y ángulo, si ambos móviles lo tienen). Además: baliza de luz, sonido, barómetro, pasos y GNSS bruto (L5 y suavizado de código).

Otras funciones: brújula con vibración, puntos y temporizadores, mensajes sin conexión, invitaciones por QR, mapa sin conexión, cartel/horario del festival, gastos, guía, **modo registro** (graba sensores, estimación y marcas de distancia real en JSONL) y **asesor de compras** (qué comprar para mejorar la precisión, con cifras del simulador).

## 2. Estructura del código (`app/src/main/java/com/faro/app/`)
- `core/`: lógica pura y probada. Protocolo y cifrado (`Protocol`, `Crypto`), fusión de posición (`Fusion`, `Near`, `PairCalibration`), GNSS (`Gnss`), geometría y mapa (`Geo`, `MapMath`), mensajes, política de envío/ahorro (`Policy`), puente Meshtastic, baliza de luz, asesor (`Advisor`), textos legales (`Legal`).
- `data/`: repositorio y preferencias, `NearFusion` (filtro de partículas / `FriendTracker`), `Recorder`/`Recording` (grabación y repetición), recordatorios.
- `service/`: servicio en primer plano `FaroService` y motores (`BleEngine`, `AwareEngine`, `UwbEngine`, `RangingEngine`, `LoraBridge`, `NearCoordinator`), `SmsReceiver`, tile de SOS.
- `ui/`: pantallas Compose (`MainActivity`, `Screens`, `FestScreens`, `MoreScreens`, `ToolsScreens`, `LightScreens`, `PosterReader`).
- `app/src/play/AndroidManifest.xml`: manifiesto que quita los permisos restringidos en la versión de Play.
- `relay/faro_relay.py`: servidor de relevo opcional (con su test).
- `store/GOOGLE_PLAY.md`: guía completa de publicación en Play (textos de la ficha en español e inglés, seguridad de datos, clasificación, declaración del servicio en primer plano y guion del vídeo).

## 3. Dos versiones (flavors)
| | `full` | `play` |
|---|---|---|
| Uso | APK instalado a mano | Google Play |
| SMS | envío automático (`SMS_DIRECT=true`) | abre el SMS escrito, el usuario pulsa enviar (notificación 13) |
| Batería | pide exención directa | abre los ajustes del sistema (`BATTERY_DIRECT=false`) |
| Pantalla completa en alarma | sí | solo si `canUseFullScreenIntent()` |
| Mapa de calles | OpenStreetMap | **ninguno** hasta definir `mapTilesUrl` y `mapAttribution` (OSM prohíbe su servidor en apps distribuidas) |
| `applicationId` | `com.faro.app` | propiedad `playAppId` (por defecto `com.faro.app`) |

Los `BuildConfig` relevantes: `SMS_DIRECT`, `BATTERY_DIRECT`, `MAP_TILES`, `MAP_ATTRIBUTION`.

## 4. Cómo compilar y probar
```
./gradlew testFullDebugUnitTest testPlayDebugUnitTest
./gradlew lintPlayRelease
./gradlew assembleFullRelease                            # APK
./gradlew bundlePlayRelease                              # AAB (necesita keystore.properties propio)
```
Las compilaciones pesadas: usar `./gradlew --stop` entre ejecuciones y no dejarlas en segundo plano (se matan). Los tests de capturas (`ScreenshotTest`, `StoreAssetsTest`) generan las imágenes de la ficha de Play en `app/build/store/`.

## 5. Pruebas y precisión (importante)
No se hicieron pruebas de campo. Hay un simulador realista (`sim/FestivalSim`) con flujos de ruido independientes por sensor, y repetición de grabaciones reales (`ReplayTest`, `RealGnssLogTest`). Los números del asesor salen de ahí. **Lo siguiente es medir en un festival real con el modo registro** y comparar.

## 6. Reglas de diseño que no se rompen
1. La clave de firma (`*.jks`, `keystore.properties`) nunca entra en el repositorio.
2. El SOS va a los amigos y a los contactos de emergencia, nunca a la policía ni a servicios oficiales.
3. Ninguna IA va incluida en el APK: la clave de Gemini la pone el usuario y se guarda solo en su móvil.
4. La ubicación solo la ven los miembros del grupo y viaja cifrada. Sin rastreadores ni publicidad.
5. No se inventan cifras de precisión: lo simulado se dice simulado y lo real sale del modo registro.
6. Todo texto de la app va en español.
