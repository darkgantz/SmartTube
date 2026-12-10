<p align="center">
  <img src="smarttubetv/src/stdarkgantz/res/mipmap-nodpi/app_banner.png" alt="DarkGantzTube" width="480">
</p>

# DarkGantzTube

Cliente de YouTube sin anuncios para **celulares Android** y **Google TV / Android TV**, de [DarkGantz Lab](https://darkgantz.uy).
Es un fork de [SmartTube](https://github.com/yuliskov/SmartTube) con interfaz táctil para celular.

## Descargar

Abrí este enlace desde el dispositivo donde lo vas a instalar:

| Dispositivo | Descarga |
|---|---|
| 📱 **Celular Android** | [DarkGantzTube-celular.apk](https://github.com/darkgantz/SmartTube/releases/latest/download/DarkGantzTube-celular.apk) |
| 📺 **Google TV / Android TV** | [DarkGantzTube-tv.apk](https://github.com/darkgantz/SmartTube/releases/latest/download/DarkGantzTube-tv.apk) |
| 🧩 Si alguna no instala | [DarkGantzTube-universal.apk](https://github.com/darkgantz/SmartTube/releases/latest/download/DarkGantzTube-universal.apk) (funciona en todos, pesa más) |

Todas las versiones: [Releases](https://github.com/darkgantz/SmartTube/releases)

Es la misma app: en un celular muestra la interfaz táctil y en una TV la interfaz para control remoto.
Se instala aparte de SmartTube (no lo reemplaza).

## Cómo instalar

### Celular
1. Abrí el link de **celular** en el navegador del teléfono y descargá el APK.
2. Tocá el archivo descargado. Si Android lo pide, permití **instalar apps desconocidas** para tu navegador.
3. Tocá **Instalar**.

### Google TV / Android TV
1. En la TV instalá la app **Downloader** (de AFTVnews) desde Google Play.
2. Abrí Downloader y escribí la dirección del link de **TV**:
   `https://github.com/darkgantz/SmartTube/releases/latest/download/DarkGantzTube-tv.apk`
3. Cuando pregunte, permití a Downloader **instalar apps desconocidas** y tocá **Instalar**.

> En Google TV, si no aparece la opción: *Configuración → Sistema → Acerca de* → tocá 7 veces **Compilación del SO Android TV** para activar las opciones de desarrollador, y después *Configuración → Apps → Seguridad → Fuentes desconocidas*.

## Novedades respecto a SmartTube

- Interfaz para celular: pestañas de secciones, feed de videos, deslizar para refrescar, carga infinita, filas horizontales, Shorts y canales.
- Identidad DarkGantz Lab: nombre, ícono, banner de TV y colores.
- Paquete propio (`uy.darkgantz.tube`): convive con SmartTube y no recibe sus actualizaciones automáticas.
- **Música sin conexión** (celular): mantené apretado un video → *Descargar audio*. Se guarda en la app y se escucha desde el botón de descargas (⬇) arriba a la derecha, aunque no tengas red, con controles en la notificación y la pantalla apagada.
- **Videos sin conexión**: mantené apretado un video → *Descargar video (sin conexión)* (720p). Se ven en Descargas → Videos, sin internet.
- **Listas sin conexión**: en Descargas → Listas tocá + para crear una; mantené apretada una canción o video → *Agregar a lista*. Se reproducen en orden, sin internet.
- **Transmitir a la TV**: tocá el ícono de transmitir arriba, elegí tu TV y los videos que toques se reproducen en ella, con controles abajo (pausa, siguiente, adelantar). Encuentra solo la app DarkGantzTube de tu Google TV en el mismo Wi-Fi; con *Vincular con código de TV* también funciona con la app oficial de YouTube de cualquier Smart TV.

En desarrollo: reproductor, búsqueda y menús táctiles.

## Compilar

Requiere JDK 17 y Android SDK 34 (build-tools 30.0.3).

```
./gradlew :smarttubetv:assembleStdarkgantzRelease
```

Los APK quedan en `smarttubetv/build/outputs/apk/stdarkgantz/release/`.
Para firmar, creá un `keystore.properties` en la raíz (está en `.gitignore`) con `storeFile`, `storePassword`, `keyAlias` y `keyPassword`.

## Créditos y licencia

Basado en [SmartTube](https://github.com/yuliskov/SmartTube) de Yuriy Liskov, bajo licencia MIT (ver [LICENSE](LICENSE)).
El README original de SmartTube está en [README.SmartTube.md](README.SmartTube.md).
DarkGantzTube no está afiliado a YouTube ni a Google.
