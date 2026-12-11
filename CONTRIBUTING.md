# Contribuir a Faro

¡Gracias por pasar! Se aceptan ideas, reportes de errores y pull requests.

## Contacto
Usa los [Issues](https://github.com/GabrielLimardo/faro/issues) del repositorio. Para vulnerabilidades mira [SECURITY.md](SECURITY.md).

## Compilar y probar
Necesitas JDK 17 o superior y el Android SDK (API 36).

```bash
./gradlew testFullDebugUnitTest testPlayDebugUnitTest
./gradlew assembleFullDebug
```

El APK de pruebas queda en `app/build/outputs/apk/full/debug/`. Una compilación de publicación lee su clave de
un `keystore.properties` que creas tú (está en `.gitignore`; **nunca subas ese archivo ni ningún `*.jks`**).

Para el servidor de relevo: `python3 -m unittest relay/test_faro_relay.py`.

## Guía
- Sin anuncios, sin cuentas y sin analítica. Un cambio que los añada no se aceptará.
- La ubicación solo la ven los miembros del grupo y viaja cifrada.
- El SOS avisa a amigos y contactos de emergencia, nunca a servicios oficiales.
- Ninguna IA va incluida en el APK. La clave de Gemini la pone el usuario.
- Todo texto visible va en español.
- No añadas permisos restringidos al manifiesto principal sin quitarlos en `app/src/play/AndroidManifest.xml`.
- No inventes cifras de precisión: di si son simuladas o medidas con el modo registro.
- La lógica va en `core/` (pura, sin Android) con su test. Los cambios de precisión se prueban en `FestivalSim` y `PositioningSimTest`.
- Ejecuta los tests antes de abrir un pull request.
- Las contribuciones se licencian bajo Apache 2.0, como el resto del código.

## Ayuda que más se necesita
- **Pruebas de campo** con el modo registro (Más → Modo registro) y sus resultados.
- Una versión para iPhone o un modo «ver a mi grupo» en web.
- Traducciones y pruebas en más modelos de móvil (UWB, Wi‑Fi RTT, Aware).
