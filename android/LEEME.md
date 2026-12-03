# ytm-rs para Android (primera etapa)

Buscar canciones y reproducirlas sin iniciar sesión, también en segundo plano.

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

Cada compilación se firma con una clave de prueba distinta: para instalar una versión
nueva, desinstala antes la anterior.

## Requisitos y límites
- Android 8.0 o posterior.
- Sin inicio de sesión, biblioteca, letras ni descargas todavía.
- En algunas redes YouTube corta el audio al llegar a 1 MiB; falta el respaldo por HLS.
- Usa APIs no oficiales de YouTube, que pueden cambiar o ir contra sus términos de uso.

Licencia: GPL-3.0, igual que el proyecto original.
