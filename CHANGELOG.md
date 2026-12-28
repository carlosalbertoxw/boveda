# Registro de cambios

Las dos apps comparten número de versión ([version.properties](version.properties)) y se
publican juntas con un tag `vX.Y.Z`, que genera en el CI un Release en borrador con el APK
firmado, los instaladores y sus sumas; la sección de cada versión de este archivo son sus notas. La
numeración sigue [versionado semántico](https://semver.org/lang/es/): sube la mayor cuando un
cambio rompe algo que ya existía, por ejemplo un respaldo que deja de abrirse.

**Cualquier cambio en el formato del respaldo se anota aquí**, con qué versiones pueden leer
los archivos nuevos y cuáles los viejos.

## [Sin publicar]

## [1.1.0] — 2026-12-28

Sincronización entre equipos por la red local.

> **Si tienes la 1.0.0 en Windows, no la desinstales: borra la bóveda.** Exporta un respaldo, guárdalo en
> otra carpeta e instala esta versión encima.

### Android y escritorio

- **Sincronización entre equipos por la red local**, sin internet ni servidores. Una computadora hace
  de principal; los teléfonos y otras computadoras se vinculan con un QR. Cada equipo
  guarda siempre en su copia, con conexión o sin ella, y se pone al día al encontrar a la principal: si
  los dos cambiaron la misma entrada se juntan los cambios, y la contraseña que no gana queda en el
  historial. Está apagada hasta que se activa en Ajustes › Sincronización. Ver [docs/sincronizacion.md](docs/sincronizacion.md).
- Si los dos equipos cambiaron las notas de la misma entrada, se conservan las dos.
- Si la principal vuelve a una copia vieja de su archivo, recupera de los demás equipos lo que había
  perdido, en vez de hacérselo perder también a ellos.
- **Si falta uno de los archivos de la bóveda, la app dice cuál.** Antes se veía como una bóveda vacía o
  por estrenar, y crear otra podía pisar lo que quedaba.
- Ajustes › **Fallos recientes**: cuándo falló algo, qué se estaba haciendo y el tipo de error. Nunca
  datos de la bóveda, y no sale del equipo.
- El editor ya no se cierra hasta que la entrada quedó guardada, y avisa si otro equipo la cambió
  mientras tanto en vez de guardar encima.
- Al abrir la bóveda por primera vez se actualiza su estructura a la versión 3, sin perder nada.
  Una versión 1.0.x ya no puede abrirla después: para volver atrás hace falta un respaldo.

### Escritorio

- **Windows: desinstalar la 1.0.0 borra la bóveda.** Se instalaba en la misma carpeta que los datos y su
  desinstalador la vacía entera. Desde esta versión la app va en `%LOCALAPPDATA%\BovedaApp`, y al
  actualizar desde la 1.0.0 los datos se conservan. **No desinstales la 1.0.0 a mano:** instala esta
  encima, o exporta antes un respaldo y guárdalo en otra carpeta.
- Vuelve la versión sin instalador para Windows, macOS y Linux, ahora en un solo archivo comprimido
  por sistema: se descomprime y se abre.
- Los avisos de abajo se quedan a la vista. Se borraban nada más salir, así que exportar o importar un
  respaldo parecía no hacer nada, hubiera salido bien o mal.

### Seguridad

- Android: la bóveda se cierra en segundo plano al cumplirse el plazo. Antes se cerraba al volver a la
  app, y mientras tanto la frase seguía en memoria.
- El código para vincular un equipo solo se acepta si lleva a la red local.
- Los avisos de error ya no repiten el mensaje interno del sistema.
- Cada versión publica la lista de componentes de terceros que lleva cada app (SBOM).
- Android: la app pide ahora el permiso de internet, que en Android es el mismo que el de la red
  local, y el de cámara al abrir el escáner. Un teléfono que no se conecta a una principal no abre
  ninguna conexión.

### Formato del respaldo

- Sin cambios: sigue en la versión 2.

## [1.0.0] — 2026-12-20

Primera versión publicada de las dos apps.

### Android y escritorio

- Gestor de contraseñas sin conexión: cifrado en dos niveles (la maestra desenvuelve una frase
  aleatoria con AES-256-GCM y esa frase cifra la base), freno exponencial a la fuerza bruta y
  borrado opcional tras N fallos.
- Papelera de 30 días e historial de contraseñas por entrada.
- Respaldo en un sobre JSON **versión 2** (lee también la 1), con la cabecera autenticada como
  AAD y su propia contraseña. Un respaldo exportado en una app se importa en la otra.
- Fusión al importar por título + usuario: gana la versión más reciente y ninguna contraseña
  se pierde.
- Ajustes → Licencias: la licencia MIT de Bóveda y las de los componentes de terceros.

### Seguridad

- PBKDF2-HMAC-SHA256 con **600 000 iteraciones**, lo que pide OWASP para SHA-256. Las bóvedas
  creadas con las 210 000 de las versiones de desarrollo se ponen al día solas al desbloquear,
  y los respaldos con 210 000 se siguen abriendo.
- Un respaldo que pida más de 10 millones de iteraciones se rechaza sin derivar nada: antes
  podía dejar la app calculando durante horas.
- Reiniciar el equipo a mitad de una espera la vuelve a empezar entera. Antes, reiniciar y
  cambiar la fecha anulaba el freno.
- Escritorio: el archivo temporal de la escritura atómica nace con permisos `600` en macOS y
  Linux, y el renombrado se fuerza al disco.
- Tres maestras equivocadas seguidas en los diálogos que la vuelven a pedir con la bóveda abierta
  (exportar, cambiarla y, en Android, activar la huella) cierran la bóveda. Esos fallos no cuentan
  para el borrado tras N intentos.
- Android: activar el desbloqueo con huella pide antes la contraseña maestra.
- Escritorio: el cierre automático cuenta el tiempo que el equipo estuvo suspendido, y la bóveda
  se cierra al suspender, apagar la pantalla o bloquear la sesión donde el sistema lo avisa.
- Android: la frase de la base se genera directamente en bytes, sin pasar por un `String` que no
  se puede poner en ceros.

### Correcciones

- Android: importar un respaldo hacía caer la app en Android 8 a 12. La lectura del archivo usaba
  una función que solo existe desde Android 13.
- Android: crear la llave de la huella ya no depende de una clase que solo existe desde Android 9
  (lint lo marcaba como error con minSdk 26).
- Importar un respaldo, reemplazando o fusionando, es una sola transacción: un fallo a mitad ya no
  deja la bóveda a medio importar. En escritorio, además, el archivo se escribe una sola vez y no
  una vez por entrada.
- Ajustes → Licencias incluye el aviso de Skia, que va dentro de los instaladores de escritorio,
  y las librerías que Skia lleva compiladas dentro.

### Formato del respaldo

- Versión 2. La leen todas las versiones 1.x. Los archivos nuevos llevan 600 000 iteraciones en
  la cabecera; cualquier lector de la versión 2 los abre, porque toma las iteraciones de ahí.
