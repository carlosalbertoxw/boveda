# Seguridad

Bóveda guarda contraseñas, así que un fallo de seguridad importa más que cualquier otro.

## Cómo reportar una vulnerabilidad

**No abras un issue público.** Usa el reporte privado de GitHub: pestaña *Security* →
*Report a vulnerability* en este repositorio. Solo lo ve el mantenedor.

Ayuda mucho incluir:

- qué app y qué versión (Android o escritorio, y el sistema operativo);
- qué se puede conseguir (leer la bóveda, saltarse el freno, alterar un respaldo sin que se note…);
- los pasos para reproducirlo, o un archivo de respaldo de prueba que lo demuestre
  (**nunca** uno con contraseñas reales).

Recibirás respuesta en un plazo razonable. Una vez corregido, el fallo se describe en el
[CHANGELOG](CHANGELOG.md) junto con la versión que lo arregla.

## Cómo comprobar una versión descargada

Cada versión se publica como un Release de este repositorio con la lista de componentes de cada app
(los `.cdx.json`, en formato CycloneDX; la 1.0.0 no la trae), un `SHA256SUMS` y una
*attestation* de procedencia por archivo, que prueba que salió del CI de este repositorio y de
ese tag. Antes de instalar:

- `sha256sum -c SHA256SUMS` comprueba que los archivos no cambiaron.
- `gh attestation verify <archivo> --repo carlosalbertoxw/boveda` comprueba de dónde salieron.
- Para el APK, `apksigner verify --print-certs` debe dar la huella SHA-256 del certificado que
  aparece en las notas del Release, la misma en todas las versiones.

Un archivo que no pase alguna de las tres no debe instalarse; si lo encuentras publicado en algún
sitio, repórtalo como una vulnerabilidad.

## Versiones que reciben correcciones

Solo la última versión publicada de cada app. Las correcciones de seguridad no se portan a
versiones anteriores: la solución es actualizar.

## Qué entra y qué no

El modelo de amenazas y sus límites están escritos en los README de cada app, en la sección
**«Lo que esto no cubre»**. Lo que aparece ahí (por ejemplo, un equipo con la bóveda abierta
y un programa malicioso con los permisos del usuario, o la falta de protección contra capturas
en macOS y Linux) es una limitación conocida, no una vulnerabilidad.

Sí interesan especialmente:

- cualquier forma de leer el contenido de la bóveda o de un respaldo sin su contraseña;
- respaldos alterados que se importen sin que el descifrado falle;
- cualquier forma de leer o cambiar la bóveda desde la red sin ser un equipo vinculado, o de
  hacerse pasar por la app principal (el diseño está en
  [docs/sincronizacion.md](docs/sincronizacion.md));
- que quede algo de la bóveda en la lista de *Ajustes › Fallos recientes*;
- incompatibilidades del formato del respaldo entre Android y escritorio;
- dependencias con vulnerabilidades conocidas que afecten a la app.
