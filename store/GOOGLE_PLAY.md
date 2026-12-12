# Faro en Google Play: todo lo que hay que rellenar

Este archivo acompaña al paquete `app-play-release.aab`. Sigue el orden de Play Console.

## 0. Antes de nada (decisiones que no se pueden deshacer)

- **ID de la app**: hoy es `com.faro.app`. Una vez subido a Play **no se puede cambiar nunca**.
  Si cambias el nombre (ver abajo), cámbialo también: en `gradle.properties` añade
  `playAppId=es.tunombre.festival` (o el que elijas) y vuelve a generar el AAB.
- **Nombre**: «FARO» es una marca de FARO Technologies (escáneres 3D), con apps en Google Play bajo el
  desarrollador «FARO» y paquetes `com.faro.*`. Es otro sector, pero ambos son «software» (clase 9) y
  podrían reclamar. Recomendación: buscar la marca en la OEPM/EUIPO antes de publicar o usar otro nombre
  (ideas: «Faro Fest», «Aquí Estoy», «Kuadrilla», «Brújula Fest»).
- **Responsable y contacto**: rellena `RESPONSABLE` y `CONTACTO` en `app/src/main/java/com/faro/app/core/Legal.kt`
  (salen en la app y en la web de privacidad).
- **Mapa de calles**: la política de OpenStreetMap prohíbe distribuir una app que use sus servidores.
  La versión de Play viene **sin mapa de calles** (usa el plano del festival) hasta que pongas un
  proveedor con clave en `gradle.properties`:
  `mapTilesUrl=https://tiles.stadiamaps.com/tiles/alidade_smooth_dark/{z}/{x}/{y}.png?api_key=TU_CLAVE`
  y `mapAttribution=© Stadia Maps © OpenMapTiles © OpenStreetMap`.

## 1. Cuenta de desarrollador

- Pago único de 25 $. Verificación de identidad (DNI) y, en cuenta personal, teléfono y dirección.
- Cuenta personal creada después del 13/11/2023: **prueba cerrada con al menos 12 personas durante
  14 días seguidos** antes de poder publicar en producción.
- **Estado de comerciante (UE, Ley de Servicios Digitales)**: si cobras por la app eres «comerciante»
  y Google mostrará tu dirección y teléfono a los usuarios. Con cuenta de empresa se muestran los de la empresa.

## 2. Ficha de la tienda (español)

**Nombre (máx. 30)**: `Faro: encuentra a tus amigos`

**Descripción breve (máx. 80)**: `Encuentra a tu grupo en festivales sin cobertura: Bluetooth, brújula y SOS.`

**Descripción completa**:

```
¿Os habéis perdido en el festival y no hay cobertura? Faro os vuelve a juntar.

Faro está hecha para festivales, conciertos y cualquier sitio con mucha gente y poca señal. Los móviles de tu grupo se hablan directamente por Bluetooth, sin internet, y se pasan las posiciones de unos a otros. Una flecha y la distancia te llevan hasta tu amigo.

📍 ENCUÉNTRALE AUNQUE NO HAYA DATOS
• Bluetooth de bajo consumo entre los móviles del grupo, con malla: los mensajes saltan de móvil en móvil.
• Flecha con brújula y distancia, y radar con todo tu grupo.
• Cuando estáis cerca: búsqueda fina con Bluetooth, Wi‑Fi y sensores de pasos. En móviles compatibles, Wi‑Fi RTT y UWB al metro o al centímetro.
• Baliza de luz: tu amigo levanta el móvil y tu cámara reconoce su destello entre focos y pantallas.
• Medir con sonido: la distancia exacta con un pitido que no se oye.

🆘 SEGURIDAD
• SOS desde la pantalla de bloqueo: avisa a tu grupo al momento y te prepara un SMS con tu ubicación para tus contactos de emergencia.
• «Llegué bien», ficha médica opcional y avisos para beber agua.

🎶 TODO EL FESTIVAL EN TU MÓVIL
• Cartel y horarios: importa el cartel (también desde una foto, leída en tu móvil), marca favoritos y ve qué ven tus amigos.
• Plano del festival sin conexión, puntos guardados (tienda, baños, barra…).
• Mensajes cortos sin cobertura, encuestas del grupo y gastos compartidos.

🔒 PRIVACIDAD DE VERDAD
Sin cuentas, sin anuncios y sin servidores que guarden tus datos. Todo va cifrado con una clave que solo tiene tu grupo: solo tu grupo puede ver dónde estás. La invitación al grupo se comparte con un QR o un enlace.

Para que funcione bien, instala Faro en los móviles de todo el grupo y abre la app antes de entrar al recinto.

Faro es independiente y no está afiliada a ningún festival.
```

**Categoría**: Social (alternativa: Mapas y navegación). **Etiquetas**: festival, amigos, sin conexión.

**Gráficos** (carpeta `graficos/`): icono 512×512, gráfico destacado 1024×500 y capturas 1080×1920.
Orden recomendado de capturas: `2_buscar`, `1_inicio`, `7_cerca`, `12_seguridad`, `8_cartel_ahora`, `5_plano`, `4_mensajes`, `11_gastos`.

### Ficha en inglés (opcional, recomendada)

**Name**: `Faro: find your friends`
**Short**: `Find your crew at festivals with no signal: Bluetooth, compass and SOS.`
**Full**: traduce la española; la estructura vale igual.

## 3. Contenido de la app (App content)

### Política de privacidad
Sube `privacy.html` a una web pública (Google Sites o GitHub Pages, gratis) y pega la URL.
La misma política está dentro de la app (Ajustes → Privacidad y en la bienvenida).

### Acceso a la app
«Toda la funcionalidad está disponible sin restricciones» (no hay inicio de sesión).
Nota para revisión: «Para probar la búsqueda hacen falta dos móviles con Faro en el mismo grupo:
crea un grupo en uno y escanea el QR con el otro».

### Anuncios
No contiene anuncios.

### Seguridad de los datos (Data safety)
- ¿Recoge o comparte datos? **Sí** (por la lectura opcional del cartel con Gemini en la nube).
- Ubicación, mensajes, nombre: **no se declaran como recogidos**: se envían cifrados de extremo a extremo
  y solo los leen los miembros del grupo (exención de Google para cifrado de extremo a extremo), y el
  desarrollador no tiene servidores que los reciban.
  - **PENDIENTE (Gabriel):** confirmar que la exención de cifrado aplica con clave de grupo compartida
    (la clave la tienen todos los miembros del grupo; no es cifrado de extremo a extremo entre pares). Decisión sin cambiar.
- **Fotos e imágenes**: recogidas, **opcional**, **tratadas de forma efímera**, finalidad
  «Funcionalidad de la app». Solo si el usuario pone su propia clave de Gemini para leer un cartel.
  No compartidas (va a Google como proveedor del servicio, a petición del usuario).
- ¿Cifrado en tránsito? **Sí**.
- ¿Se pueden borrar los datos? **Sí**: todo está en el móvil y se borra desde la app o desinstalando.

### Clasificación de contenido (cuestionario IARC)
Categoría «Todas las demás apps». Sin violencia, sexo, lenguaje ni drogas. **Sí** permite a los
usuarios interactuar (mensajes entre miembros de un grupo privado) y **sí** comparte la ubicación
con otros usuarios. Resultado esperado: PEGI 12 / USK 12 aprox.

### Público objetivo
Mayores de 16 (marca 16–17 y 18+). No está dirigida a niños.

### Ubicación precisa (ACCESS_FINE_LOCATION)
Función: «Encontrar a los miembros de tu grupo en recintos con mucha gente: la app muestra la
dirección y la distancia exacta hasta cada amigo». Por qué no basta la aproximada: «a 2 km de
precisión no se puede guiar a una persona hasta otra entre miles; hace falta precisión de metros».

### Permisos de servicios en primer plano (FGS)
- `location`: **Uso compartido de la ubicación con otros usuarios** (ubicación en tiempo real del
  usuario compartida con su grupo mientras el servicio está activo, iniciado por el usuario y con
  notificación visible).
- `connectedDevice`: **Comunicación con dispositivos externos** (Bluetooth LE con los móviles del grupo
  y nodos LoRa Meshtastic).
- **Vídeo** (YouTube oculto, 30–60 s): ver guion abajo.

### Guion del vídeo de demostración
1. Abrir Faro por primera vez: se ve el recuadro «Antes de dar permisos» (divulgación).
2. Pulsar «Dar permisos» y conceder ubicación «mientras se usa», Bluetooth y notificaciones.
3. Crear un grupo y unir el segundo móvil escaneando el QR.
4. Pulsar «Buscar» en un amigo: flecha y distancia.
5. Salir al escritorio: se ve la notificación de Faro activa y la posición del amigo se sigue
   actualizando (el servicio en primer plano).
6. Parar Faro desde la notificación.

### Otras declaraciones
- **Noticias, Salud, Finanzas, Gobierno**: no aplica. **Funciones de IA**: la lectura del cartel usa
  IA en el móvil (Gemini Nano) u opcionalmente en la nube con la clave del usuario; no genera contenido
  para otros usuarios.

## 4. Versión

- Pista: **Prueba cerrada** → lista de 12+ correos (grupo de Google o lista) → 14 días.
- Notas de la versión: «Primera versión pública de Faro.»
- Firma: deja que Google gestione la clave de la app (Play App Signing). La clave con la que se firma
  este AAB (`faro-release.jks`) es la **clave de subida**: guárdala con su contraseña en dos sitios.
  SHA‑256 del certificado: se ve en Play Console al activar Play App Signing.

## 5. Diferencias de la versión de Play con la completa

| | Completa (APK directo) | Google Play |
|---|---|---|
| SMS de respaldo automáticos | Sí | No (Play solo deja SMS a la app de mensajes) |
| SOS a contactos | SMS automático cada 2 min | SMS preparado en tu app de mensajes, pulsas enviar |
| Alarma SOS a pantalla completa | Sí | Notificación urgente (Play solo deja pantalla completa a llamadas y alarmas) |
| Quitar optimización de batería | Diálogo directo | Abre los ajustes de batería |
| Mapa de calles | OpenStreetMap | Proveedor con clave (configurable) |
