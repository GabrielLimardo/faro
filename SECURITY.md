# Política de seguridad

Faro cifra las posiciones y mensajes con la clave del grupo. Si encuentras un fallo que afecte a la
privacidad o la seguridad de las personas (cifrado, identificadores, SOS, el servidor de relevo…):

1. **No lo publiques en un issue abierto.**
2. Usa [Reportar una vulnerabilidad](https://github.com/GabrielLimardo/faro/security/advisories/new) de GitHub, o escribe a nimbolabs.apps@gmail.com.
3. Indica la versión, los pasos para reproducirlo y su impacto.

Responderemos lo antes posible. Es un proyecto personal, sin plazos garantizados.

## Limitaciones conocidas del diseño
- Una sola clave de grupo compartida: quien la tenga puede ver las posiciones, y no hay forma de expulsar a un miembro sin crear un grupo nuevo.
- El MAC de los paquetes es de 4 bytes y los identificadores efímeros también (el paquete entero son 25 bytes).
- La clave del grupo y la clave de Gemini se guardan en las preferencias privadas de la app.
- El servidor de relevo no autentica a quien pregunta.
