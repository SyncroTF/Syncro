# Syncro

Reproductor de música para Android con letras palabra por palabra, creado por **TF Studios**.

Syncro está construido sobre **[KuroMusic](https://github.com/KiritoAPT2/KuroMusic)** de KiritoAPT2 (GPLv3): su motor de
YouTube Music, su reproductor, su crossfade con dos reproductores, su ecualizador y el resto de su base.
Las letras palabra por palabra y su estilo vienen de **Spicy Lyrics Mobile** (AGPLv3).

## Qué cambia respecto a KuroMusic

- Marca, nombre y paquete propios (`com.syncro.music`).
- Actualizaciones desde los lanzamientos de [SyncroTF/Syncro](https://github.com/SyncroTF/Syncro).
- Modos de rendimiento y ajuste automático según el teléfono.
- Sin donaciones, sin Cast y sin barra de volumen en el reproductor.

## Licencia

El código de KuroMusic se distribuye bajo GPLv3 (ver `LICENSE`). Al sumarse código de Spicy Lyrics Mobile (AGPLv3), el conjunto se
publica bajo AGPLv3; ambas licencias lo permiten (GPLv3 §13). Conserva los avisos de autor de cada archivo.


## Letras de Spicy Lyrics

Spicy Lyrics es la fuente preferida de letras. Para activarla, escribe tu clave publicable en la app
(Ajustes → Letras → "API Key de Spicy Lyrics") o ponla en `local.properties` (o variable de entorno):

    SPICY_LYRICS_CLIENT_KEY=sl_pk_...

Sin clave, la fuente se desactiva sola y las demás siguen funcionando. No subas tu clave al repositorio.

El renderer de Spicy Lyrics Mobile está copiado en `app/src/main/java/com/tx24/spicyplayer/lyrics/spicy`.
En Ajustes → Letras, "Estilo de letras Spicy" alterna entre ese estilo y el clásico.

## Publicar una versión

1. Compila la variante `prodRelease` (siempre en el mismo PC, para conservar la firma).
2. Crea en GitHub un lanzamiento con la etiqueta `v1.0.0-beta.1` (o la que toque).
3. Adjunta el APK, por ejemplo `Syncro-v1.0.0-beta.1.apk`.

