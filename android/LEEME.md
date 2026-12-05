# ytm-rs para Android (versión 3.2)

Buscar, reproducir (también en segundo plano), biblioteca con me gusta y playlists, descargas,
radio, letras e importación desde Spotify.

## Cómo obtener el APK
1. Haz un fork del repositorio en GitHub.
2. En tu fork, abre la pestaña **Actions** y habilita los flujos.
3. **Add file → Upload files**: arrastra la carpeta `android` y confirma.
4. **Add file → Create new file**: escribe como nombre `.github/workflows/android.yml`,
   pega el contenido de ese archivo y confirma.
5. En **Actions → Android APK** espera a que termine (o usa **Run workflow**).
6. Descarga el artefacto `ytm-rs-android`, descomprímelo e instala `app-debug.apk` en el
   teléfono (permite instalar apps de origen desconocido).

Si falla, abre el paso en rojo y copia el error.

La firma usa los secretos `KEYSTORE_B64` y `KEYSTORE_PASSWORD` del repositorio.

## Novedades de la 3.2 (reúne de la 2.9 a la 3.2)
**Para subirla hacen falta las carpetas `android` y `src`.**

- Play en audífonos o coche retoma la fila aunque la app esté cerrada.
- Descargas con reintentos y porcentaje; lo pendiente se retoma al abrir la app.
- El reproductor toma el color de la carátula y tiene **Relacionados**.
- En tus playlists: agregar canciones con sugerencias. En cualquier lista: seleccionar varias.
- Buscar en la Biblioteca y en las playlists descargadas.
- Igualar el volumen, fundido entre canciones, velocidad y ecualizador del teléfono (Ajustes).
- **Explorar** (en Inicio), **Resumen** (en Biblioteca), widget y descarga automática de "Me gusta".

## Novedades de la 2.8 (reúne de la 2.5 a la 2.8)
**Para subirla hacen falta las carpetas `android` y `src`** (cambia `src/innertube.rs`).

- La música se pausa con llamadas y otras apps (se puede quitar en Ajustes).
- Las descargas siguen con la app en segundo plano, con su notificación.
- Girar la pantalla ya no pierde lo abierto; Atrás en Cola o Letra vuelve a la carátula.
- "Guardar en una playlist" muestra tus playlists.
- Arrastrar para ordenar la fila y tus playlists (dentro de lo visible en pantalla).
- Deslizar una canción a la derecha la agrega a la fila.
- Temporizador de apagado, en el menú de la canción.
- Sin conexión: abre en Descargas, con las carátulas y letras ya vistas.
- **Ajustes** (Biblioteca › Ajustes): pausa con otras apps, ahorro de datos, solo Wi-Fi,
  tamaño de caché e historial de YouTube (apagado de origen).
- Abrir y compartir enlaces de YouTube. Para abrirlos al tocarlos, en Android 12 o posterior:
  Ajustes del teléfono › Apps › ytm-rs › Abrir de forma predeterminada › agregar enlaces.
- Android Auto. Como la app no viene de Play Store, en Android Auto hay que activar el modo de
  desarrollador (tocar varias veces la versión) y luego "Fuentes desconocidas".

## Novedades de la 2.4
- **Búsqueda de álbumes, playlists y artistas**: al escribir aparecen los filtros Todo, Álbumes,
  Playlists y Artistas.
- **Biblioteca**: pestañas de playlists, álbumes guardados y artistas que sigues, con orden A–Z.
- **Gestión**: guardar o quitar álbumes y playlists, seguir artistas y, en tus propias playlists,
  cambiar el nombre y la privacidad o eliminarlas.
- **Historial** (Biblioteca › Historial): lo escuchado en este teléfono, por día, hasta 500
  entradas, y aparte el historial de tu cuenta de YouTube Music (solo lectura).
- Corregido el error de compilación: `SpotifyCallbackActivity.kt` queda vacío (se puede borrar).

## Novedades de la 2.3
- **Editar la fila**: en la vista Cola del reproductor, cada canción tiene botones para subirla,
  bajarla o quitarla, y "Limpiar lo que sigue" vacía lo que falta (y apaga la radio).
- **Precarga**: mientras suena una canción, la app ya pide los datos de las dos siguientes y lee
  hasta 90 s de audio por adelantado, así que el cambio es inmediato y aguanta una señal débil.
- **Caché de audio** (hasta 300 MB): lo que escuchaste se guarda en el teléfono; volver a oírlo, o
  retroceder dentro de la canción, no gasta datos, y una canción oída completa suena sin conexión.
  Se borra desde la pestaña Descargas ("Caché de audio" › Borrar). Las canciones descargadas no
  pasan por la caché.

## Novedades de la 2.2
- **La fila se recuerda**: al abrir la app sigue la cola, la canción y el segundo donde la dejaste
  (en pausa), con el aleatorio, la repetición y la radio como estaban.
- **Una canción que falla ya no detiene la música**: pasa a la siguiente (hasta 5 seguidas).
- **Tocar la notificación abre la app en el reproductor.** En Android 13 o posterior la app pide
  permiso para mostrar notificaciones.
- **Me gusta a la vista** en el reproductor y en el mini reproductor.
- **Icono propio** (también en versión monocroma para los iconos con tema) y en la notificación.
- **Spotify sin pasos engorrosos**: solo inicias sesión en la página de Spotify, como en la app de
  escritorio. Ya no hace falta Premium, ni crear una app de desarrollador, ni pegar un Client ID.
  Las playlists públicas por enlace se leen completas.

## Requisitos y límites
- Android 8.0 o posterior.
- La sesión de Google y la de Spotify se guardan en el almacenamiento privado de la app.
- Spotify: si entras con "Continuar con Google/Facebook/Apple" y la página no lo permite dentro de
  la app, usa tu correo y contraseña de Spotify (o "iniciar sesión sin contraseña" con código).
- En algunas redes YouTube corta el audio al llegar a 1 MiB; la app lo evita leyendo por trozos.
- Usa APIs no oficiales de YouTube y de Spotify, que pueden cambiar o ir contra sus términos de uso.

Licencia: GPL-3.0, igual que el proyecto original.

Las letras vienen de LRCLIB (lrclib.net).
