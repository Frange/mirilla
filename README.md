# Mirilla

Visor y mando local para cámaras IP wifi basadas en la plataforma Tuya, para **Android**, **macOS** y **Windows**
(Kotlin Multiplatform + Compose). Habla con la cámara dentro de tu red, sin pasar por la nube.

Proyecto personal, **no oficial**. Probado con una sola cámara (PTZ interior de 4 MP).

## Qué hace

- Vídeo en directo (RTSP), con sonido que se puede silenciar y reconexión automática.
- Mover la cámara: cruceta o arrastrando sobre el vídeo.
- Modo privacidad, visión nocturna, antiparpadeo, detección y seguimiento, sensibilidad, sirena, volumen, etc.
- Fecha y hora abajo a la derecha.
- Exportar e importar las claves cifradas, por fichero o a través de un servidor de casa.

No reproduce las grabaciones de la tarjeta SD ni permite hablar por la cámara.

## Qué necesitas

1. La cámara dada de alta en la app del fabricante y con **ONVIF activado** (ahí se pone la contraseña del vídeo).
2. En Mac y Windows, [VLC](https://www.videolan.org/) instalado (en Windows, el de 64 bits).
3. Para moverla y cambiar ajustes, su **Device ID** y **local key**:
   crea un proyecto Cloud en [platform.tuya.com](https://platform.tuya.com), vincula tu cuenta de la app y ejecuta
   `python3 tools/leer_tuya.py DEVICE_ID`. La clave queda en `tuya_local.json`, que no se sube al repositorio.

La local key cambia si vuelves a emparejar la cámara.

## Pantalla

Con el dispositivo apaisado (y en el ordenador) el panel va a la derecha; en vertical, debajo del
vídeo. Doble toque o doble clic sobre el vídeo: pantalla completa. Para salir, otra vez lo mismo,
Atrás en Android o Escape en el ordenador.

## Avisos de movimiento (solo Android)

El botón **Avisos al móvil** deja un servicio escuchando la cámara y notifica el movimiento (o el
ruido), como mucho una vez por minuto.

- Solo funciona con el móvil en el wifi de la cámara: fuera de casa no avisa.
- Android mostrará una notificación fija mientras escucha; desde ella se puede desactivar.
- Ajustes de Android → Apps → Mirilla → Batería → **Sin restricciones**, para que no lo duerma.
- Tras reiniciar el móvil hay que abrir la app una vez.
- Cada cámara avisa de una forma: se atiende al protocolo local de Tuya y a los eventos ONVIF.
  `bash tools/escuchar_movimiento.sh IP` muestra cuál usa la tuya. `python3 tools/probar_capacidades.py IP`
  comprueba si da foto instantánea y si admite hablar con ella.

## Compilar

Con JDK 21 y el SDK de Android (crea `app/local.properties` con `sdk.dir=/ruta/al/sdk`):

    ./build.sh

Deja `Mirilla.app` y `Mirilla-<versión>.apk` en la raíz. El APK va firmado con la clave de depuración.
La app de Mac no está notarizada: si macOS la bloquea, Ajustes del Sistema → Privacidad y seguridad → Abrir igualmente.

Para publicar esa versión en GitHub Releases (con los cambios ya subidos):

    ./release.sh

La app de Windows no se puede generar desde el Mac: al publicar la release, GitHub Actions
(`.github/workflows/windows.yml`) la compila y añade el `.msi` y la versión portable.
Para descargarlas a la raíz: `gh release download v<versión> -p "*windows*"`.

## Llavero en casa (opcional)

    bash llavero/instalar.sh usuario@ip-de-tu-raspberry

Un servicio mínimo que guarda la copia **ya cifrada** de las claves. Cualquiera en tu red puede
descargarla o sustituirla, así que usa una frase larga. No lo expongas a internet.

## Si no se activa o no conecta

- Si la cámara se empareja usando los datos del móvil pero no en casa, revisa el **DNS que reparte tu router**.
- `tools/buscar_camaras.py`, `tools/diagnostico.sh` y `tools/probar_rtsp.py` ayudan a localizarla y a encontrar la ruta del vídeo.

## Aviso legal

Esto es información general, no asesoramiento jurídico.

- **Sin afiliación.** Mirilla no está hecha, respaldada ni revisada por Tuya, Moes ni ningún fabricante.
  Sus nombres y marcas pertenecen a sus dueños y se citan solo para indicar compatibilidad.
- **Cómo se comunica.** El vídeo usa RTSP, un estándar. El control usa una implementación propia del
  protocolo local de Tuya, que no publica Tuya como especificación abierta: se basa en lo documentado por
  la comunidad, en particular [tinytuya](https://github.com/jasonacox/tinytuya). Solo se usa contra
  dispositivos propios y con sus propias claves, con fines de interoperabilidad. No modifica el firmware.
  Revisa las condiciones de tu cuenta de Tuya y del fabricante; un cambio de firmware puede romper el control.
- **Videovigilancia.** El uso puramente doméstico queda fuera del RGPD, pero no si la cámara enfoca la vía
  pública, zonas comunes o propiedades ajenas. Avisa a quien pueda ser grabado (invitados, personal de la casa)
  y no grabes conversaciones en las que no participas: en España puede ser delito.
- **Sin garantía.** No la uses como único sistema de seguridad.

## Licencia y componentes

El código es **GPL-3.0** (ver `LICENSE`), porque las versiones de Mac y Windows usan [vlcj](https://github.com/caprica/vlcj), que es GPL-3.0.

| Componente | Licencia |
|---|---|
| Kotlin, kotlinx, Compose Multiplatform, Material Icons | Apache 2.0 |
| AndroidX Media3 (vídeo en Android) | Apache 2.0 |
| multiplatform-settings | Apache 2.0 |
| vlcj (vídeo en Mac y Windows) | GPL 3.0 |
| VLC / libVLC (se instala aparte) | LGPL 2.1+ / GPL 2+ |
| Java incluido en las apps de Mac y Windows | GPL 2.0 con excepción Classpath |
