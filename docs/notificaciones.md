# Notificaciones

Near avisa de tu gente aunque la app esté cerrada (Firebase Cloud Messaging) y te recuerda tus propias
actividades antes de que empiecen (alarmas del teléfono). El envío requiere que Firebase y la función de Supabase estén configurados.

## Qué se notifica

| Aviso | Cuándo | Cómo llega |
|---|---|---|
| Inicio de actividades | Una persona conectada empieza una actividad que comparte contigo | Push (pg_cron cada minuto) |
| Cambios de estado | Alguien comparte, cambia o quita su estado, o este vence | Push (disparador y pg_cron) |
| Mensajes recibidos | Te llega un mensaje rápido | Push (disparador) |
| Antes de tus actividades | De 1 a 180 minutos antes, según el tipo o la actividad | Alarma local, sin red |
| Ya está libre | Pediste «Avísame cuando esté libre» y esa persona terminó su actividad o estado | Push (pg_cron cada minuto) |
| Planes | Te proponen un plan, o responden al que propusiste | Push (disparador) |
| Sincronización de horarios | Te solicitan sincronizar tu horario, o aceptan tu solicitud | Push (disparador) |

- Cada aviso de tu gente solo llega si esa persona comparte esa información contigo y no la silenciaste.
- Los interruptores de Perfil → Notificaciones se aplican en el teléfono: el servidor envía avisos de
  datos y la app decide si mostrarlos. Con Near en pantalla, los mensajes y cambios de actividad o
  estado usan sus avisos locales. Las propuestas de planes y solicitudes de sincronización también
  muestran el push con la app abierta, porque no tienen un aviso local que lo reemplace.
- Las solicitudes y propuestas recibidas respetan el silencio del contacto y el interruptor de mensajes.
  Las respuestas a planes o sincronizaciones que pediste se muestran como «Avisos que pediste».
  Ambos eventos actualizan Personas en tiempo real.
- El recordatorio está apagado por defecto. Llega a la hora exacta si Android permite alarmas exactas;
  si no, puede retrasarse unos minutos (la app ofrece permitirlas).

### Alarmas en Near 2.0.0

En **Perfil → Alarmas y recordatorios** puedes configurar clases y trabajo por modalidad. En **Horario → ⋮ → Avisos de esta actividad** puedes reemplazar la regla general, añadir varias anticipaciones diferentes o silenciar esa actividad. Los cambios de avisos se guardan por cuenta en este teléfono.

- Para una clase a las 08:00, elige 1 h 25 min de anticipación para que la alarma suene a las 06:35. Con el aviso previo de 15 min verás una notificación silenciosa a las 06:20. Puedes elegir 5, 10, 15 o 30 min o desactivarla.
- **Omitir una vez** afecta solo a esa alarma de esa fecha. Deslizar el aviso previo conserva la alarma. Puedes restaurarla antes de que llegue su hora desde **Hoy** o **Perfil**. El widget **Near · Mi día** también permite omitir la próxima alarma.
- Cuando ya suena, **Detener** o descartar la notificación corta el sonido y la vibración. En Near hay un botón para detenerla desde cualquier pestaña. Si no haces nada, se detiene al alcanzar la duración elegida (30 s, 1, 2, 3 o 5 min) y queda un recordatorio normal.
- **Posponer** permite elegir entre 1 y 180 min y nunca programa un aviso después del inicio. Cada aplazamiento se comprueba contra la actividad actual. Si coinciden dos alarmas, se atienden en orden.
- **Pausar alarmas hoy** respeta la fecha local en la que sonaría cada alarma. Los avisos normales siguen activos. La omisión y la pausa se conservan al reiniciar.
- **Avisar al salir** usa el tiempo de traslado. Si coincide con un aviso de preparación, Near conserva este último para evitar duplicados. Puedes silenciar la salida cuando el teléfono ya está en un lugar guardado de la misma categoría. El aviso por llegar tarde tiene su propio interruptor.
- Prueba el sonido o programa una prueba en un minuto. Revisa en Perfil si Android bloquea las notificaciones, las alarmas exactas o la pantalla completa. Si el sistema impide arrancar el servicio de audio, Near intenta mostrar un recordatorio normal.

### Avisos de personas

El **Modo descanso** y el silencio temporal de una conexión se aplican en este teléfono. El modo descanso puede cruzar la medianoche y deja activas tus alarmas. Los cambios rápidos de estado de una misma persona se agrupan durante un minuto. Al sincronizar, Near puede avisarte de cambios en actividades que sigues.

**Avisos recientes** muestra hasta 50 entradas de las últimas 24 horas. Los mensajes se identifican por el remitente, sin copiar el contenido del chat al historial. Puedes borrarlo desde Perfil. También se limpia al salir de la cuenta.

## Piezas

- `app`: `push/` (token y servicio de FCM), `reminders/` (alarma del recordatorio), configuración de
  Firebase generada en compilación para el identificador `com.example.near`.
- `supabase/migrations/20261117210000_notificaciones_push.sql`: tabla `push_tokens`, RPC
  `register_push_token`/`unregister_push_token`, audiencia y disparadores.
- `supabase/migrations/20261117210100_programar_avisos_push.sql`: `pg_net`, `pg_cron` y el trabajo
  `near-push-due-events` (cada minuto).
- `supabase/migrations/20261117220000_secreto_avisos_push.sql`: genera en Vault el secreto compartido y
  la URL de la función.
- `supabase/functions/send-push`: firma con la cuenta de servicio de Firebase y envía por la API v1 de FCM.
- `supabase/migrations/20261124153547_avisos_sincronizacion_y_planes_en_vivo.sql`: push para solicitudes
  y aprobaciones de sincronización; publicación de planes y solicitudes en Realtime.

## Despliegue (una vez)

El proyecto FindMeDB ya tiene las tres migraciones de push. Despliega la versión de `send-push` de esta rama antes de publicar el APK, porque el cliente valida el destinatario que incluye cada aviso.

Para los avisos de sincronización, despliega primero `send-push` con los tipos `schedule_follow` y
`schedule_follow_answer`; después aplica la migración `20261124153547` y publica el APK de esta rama.
La función anterior rechaza esos tipos, y un APK anterior no sabe mostrarlos. La migración también
habilita las actualizaciones en vivo de planes y solicitudes; los mensajes existentes no se reenvían.

Usa el registro existente de `com.example.near` en el proyecto Firebase `near-c8d8c`. Descarga su
`google-services.json` y guárdalo en `app/google-services.json` para compilar localmente. En GitHub,
configura el secreto `NEAR_FIREBASE_CONFIG` con el contenido completo de ese JSON. Gradle busca
la entrada de `com.example.near`.
Una compilación sin esa configuración conserva los recordatorios locales y los avisos en primer plano.

1. **Migraciones**: `npx supabase db push --remote --skip-vault` para aplicar las migraciones pendientes del lanzamiento.
2. **Función**: `npx supabase functions deploy send-push --remote=ymqsgxmpqushzghkoncg --use-api`
   (`verify_jwt = false` viene de `supabase/config.toml`).
3. **Secreto compartido**: lo genera la propia base de datos en Vault (`near_push_secret`, junto con la
   URL `near_push_url`); la función lo lee con la clave de servicio mediante `push_webhook_secret()`.
   No hay que crearlo ni copiarlo. `PUSH_WEBHOOK_SECRET` es opcional y solo lo reemplazaría.
4. **Clave de Firebase**: en Supabase → Edge Functions → Secrets, crear `FCM_SERVICE_ACCOUNT` con el JSON
   completo de la cuenta de servicio (Firebase → Configuración del proyecto → Cuentas de servicio →
   Generar nueva clave privada). **Nunca** se guarda en el repositorio.

Mientras falte la clave de Firebase, la función responde 503 y no se envía nada; nada falla en la app.

## Límites conocidos

- El proyecto gratuito de Supabase se pausa tras una semana sin uso; mientras esté pausado no hay avisos.
- En Xiaomi/POCO conviene activar *Inicio automático* para Near y quitarle el ahorro de batería.
- Si el cron de un minuto se salta una ejecución, ese inicio de actividad no se notifica.
- El workflow valida `com.example.near` en los PR y en el APK firmado de cada lanzamiento.

## Verificación del primer APK con el nuevo paquete

Instala el APK con `com.example.near` desde GitHub e inicia sesión con tu cuenta. Comprueba los horarios
y contactos sincronizados, elige tus ajustes de avisos y vuelve a añadir tus widgets. Cuando termine
la transición, verifica las siguientes actualizaciones instalando un APK firmado sobre otro con el
mismo paquete `com.example.near`.

Con dos cuentas vinculadas en dispositivos con Google Play, comprueba un mensaje y un cambio de
estado en segundo plano. Abre Near y confirma que el mismo aviso no vuelve a sonar. Prueba el
silencio, la desvinculación y que un recordatorio abra Horario. Repite el recordatorio con y sin
el permiso de alarmas exactas.

Para el modo alarma, prueba con la pantalla bloqueada y desbloqueada, con Near cerrado, *Posponer* y
*Detener* desde la pantalla y desde la notificación, un sonido distinto del predeterminado y el
reinicio del teléfono con una alarma pendiente.
