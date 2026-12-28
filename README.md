# Bóveda

Gestor de contraseñas local, en dos apps que comparten funciones, interfaz y **formato de
respaldo**: un archivo exportado en el teléfono se importa en la computadora, y al revés. Si
quieres la misma bóveda en varios equipos, se sincronizan por tu red local, sin internet.

| Proyecto | Qué es | Tecnología | Documentación |
|---|---|---|---|
| [`boveda-android/`](boveda-android) | App para Android 8.0+ (minSdk 26 · targetSdk 36) | Kotlin + Jetpack Compose, Room + SQLCipher | [README](boveda-android/README.md) |
| [`boveda-desktop/`](boveda-desktop) | App para Windows, macOS y Linux | Kotlin + Compose Multiplatform, archivo AES-256-GCM | [README](boveda-desktop/README.md) |
| [`boveda-nucleo/`](boveda-nucleo) | Código que comparten las dos | Kotlin/JVM puro; solo depende de kotlinx.coroutines y ZXing | abajo |

Las dos apps son builds de Gradle independientes, cada una con su propio `gradlew`, y las dos
incluyen el núcleo con `includeBuild`: Gradle lo compila como parte de cada una, sin publicar nada.
Los comandos se lanzan desde la carpeta de cada app.

---

## En común

- **Sin internet.** Ni nube, ni cuentas, ni telemetría. Lo único que usa la red es la
  sincronización, que está apagada hasta que la activas y no sale de la red local.
- **Sincronización opcional** entre equipos: una computadora hace de principal y los demás se
  vinculan con un QR. Cada equipo guarda siempre en su copia, con conexión o sin ella, y al
  encontrarse con la principal los cambios se juntan sin perder ninguna contraseña. Todo va por HTTPS
  con el certificado fijado. El diseño y sus límites están en
  [docs/sincronizacion.md](docs/sincronizacion.md).
- **El mismo esquema de cifrado de dos niveles:** la contraseña maestra (PBKDF2-HMAC-SHA256,
  600 000 iteraciones) desenvuelve con AES-256-GCM una frase aleatoria, y esa frase es la que
  cifra la base. Cambiar la maestra no recifra nada.
- **Nunca se crea una bóveda encima de otra.** Si falta uno de los dos archivos, la app dice cuál en vez
  de empezar con una vacía.
- **Los fallos se quedan en el equipo.** Ajustes › Fallos recientes dice cuándo falló algo, qué se estaba
  haciendo y de qué tipo fue el error. Nunca datos de la bóveda, y se puede borrar.
- **Freno a la fuerza bruta** con tres intentos gratis y castigo exponencial medido con dos relojes.
  Con la bóveda abierta, tres maestras equivocadas seguidas en los diálogos que la vuelven a pedir
  la cierran.
- **Papelera de 30 días e historial de contraseñas** por entrada.
- **Respaldo** en un sobre JSON versión 2 (lee también la 1) con cabecera autenticada como AAD y su
  propia contraseña. Al importar, la misma cuenta es título + usuario, gana la versión más reciente
  y ninguna contraseña se pierde.

### El núcleo compartido

Lo que tiene que ser idéntico en las dos apps vive una sola vez, en `boveda-nucleo/`:

| | |
|---|---|
| `seguridad/Sobre.kt` | AES-256-GCM |
| `seguridad/Kdf.kt` | PBKDF2, iteraciones y medidor de fuerza |
| `seguridad/Generador.kt` | Contraseñas con `SecureRandom` |
| `seguridad/Candado.kt` | De la maestra a la frase: abrir, cambiarla, comprobarla y notar que falta un archivo |
| `seguridad/Ausencia.kt` | Cuándo se cierra la bóveda con la app en segundo plano |
| `seguridad/Freno.kt` | El freno a la fuerza bruta (los dos relojes) y el cierre tras tres maestras equivocadas con la bóveda abierta |
| `datos/Credencial.kt`, `datos/HistorialContrasena.kt` | El modelo, sin nada de cómo lo guarda cada app |
| `datos/Credenciales.kt` | Guardar, apartar, importar y buscar, igual sobre la base de cada app |
| `datos/Respaldo.kt` | El formato del archivo de respaldo |
| `datos/Fusion.kt` | Qué entra, qué se actualiza y qué se omite al importar |
| `datos/Mezcla.kt` | Qué queda de una entrada que cambió en dos equipos sin conexión |
| `datos/Papelera.kt` | El plazo de 30 días |
| `sincronizacion/` | El protocolo entre equipos, los dos lados de la conversación, TLS y el QR |
| `Fallos.kt` | La lista de Ajustes › Fallos recientes |
| `Licencias.kt` | El texto de Ajustes → Licencias |
| `Trazo.kt` | Los iconos de las dos apps |

Sus pruebas corren desde cualquiera de las dos apps:

```bash
cd boveda-desktop && ./gradlew :boveda-nucleo:test
```

Que las dos apps usen el mismo código no demuestra que ese código siga la especificación del
formato. Por eso `CompatibilidadFormatoTest` lo contrasta con un respaldo escrito por una
implementación independiente en Node.js
([herramientas/respaldo-referencia.mjs](boveda-nucleo/herramientas/respaldo-referencia.mjs)),
y la app de Android repite la lectura con el org.json de Android (`RespaldoAndroidTest`) y en un
Android de verdad, con su proveedor de PBKDF2 (`FlujoRespaldoTest`, instrumentada).

## En qué se diferencian

| | Android | Escritorio |
|---|---|---|
| Base | SQLCipher + Room, con migraciones | Un solo archivo `boveda.dat` cifrado, con escritura atómica |
| Sincronización | Se conecta a la principal | Puede ser la principal o conectarse a otra |
| Desbloqueo con huella | Sí (Keystore/TEE) | No: no hay una API común a Windows Hello, Touch ID y Linux |
| Protección contra capturas | `FLAG_SECURE` | Solo en Windows (`SetWindowDisplayAffinity`) |
| Pruebas propias | JVM (Robolectric) + instrumentadas contra SQLCipher, con la app entera | JVM, con flujos completos y pantallas |
| Entregable | APK firmado | `.msi`/`.exe`, `.dmg`, `.deb`/`.rpm`, y una versión portable por sistema |

## Construir

Gradle corre sobre un **JDK 21** —lo fija `gradle/gradle-daemon-jvm.properties` de cada app,
porque detekt 1.23 no arranca sobre los JDK más nuevos (falla con el 26)— y lo busca solo entre
los JDK instalados: sirve el JBR 21 que trae Android Studio. El `java` del sistema puede ser otro, y
no hace falta `JAVA_HOME`.

```bash
cd boveda-android && ./gradlew :app:assembleDebug
```

```bash
cd boveda-desktop && ./gradlew run
```

La firma del APK, las pruebas instrumentadas, los instaladores de escritorio y el razonamiento de
seguridad completo están en el README de cada app.

Las versiones de todas las dependencias de las tres builds están en un solo archivo:
[boveda-android/gradle/libs.versions.toml](boveda-android/gradle/libs.versions.toml). Cómo proponer un
cambio está en [CONTRIBUTING.md](CONTRIBUTING.md).

## Versiones y publicación

- La versión de las dos apps vive en [version.properties](version.properties). Los cambios se
  anotan en el [CHANGELOG](CHANGELOG.md).
- Para publicar: subir la versión, anotar el CHANGELOG, crear el tag `vX.Y.Z` y subirlo.
  [publica.yml](.github/workflows/publica.yml) comprueba que el tag coincida con la versión y esté
  en `main`, genera los instaladores y las versiones portables de los tres sistemas, firma el APK y
  deja un **Release en borrador** con todo, la lista de componentes de cada app (SBOM, en CycloneDX), un
  `SHA256SUMS` y una *attestation* de procedencia por archivo. El borrador se revisa y se publica a mano.
- La firma del APK ocurre en el *environment* `publicacion` de GitHub, que pide aprobación manual y
  solo acepta tags `v*`. Es el único sitio donde existe el keystore, como cuatro secretos del
  environment (ver [el README de Android](boveda-android/README.md#firmar-en-el-ci)).
- Quien descarga puede comprobar lo que recibe con `sha256sum -c SHA256SUMS`,
  `gh attestation verify <archivo> --repo carlosalbertoxw/boveda` y, para el APK,
  `apksigner verify --print-certs`, comparando la huella con la de las notas del Release.

### Retirar una versión mala

Una versión publicada no se cambia ni se borra: quien la bajó tiene que poder comprobarla. Lo que se
hace es dejar de ofrecerla y publicar otra.

1. Quitarle el puesto de última versión y marcarla como preliminar:
   `gh release edit vX.Y.Z --prerelease --latest=false`.
2. Poner al principio de sus notas qué falla y qué hacer mientras tanto. Si puede perder datos, lo
   primero es cómo sacar un respaldo.
3. Corregir y publicar **un número mayor**, aunque la corrección sea volver al código anterior. Ni
   Android ni el instalador de Windows ponen una versión menor encima, y desinstalar en Android borra la
   bóveda.
4. Si la versión mala cambió la estructura de la base, la siguiente tiene que saber abrirla: volver al
   código de antes no vale, porque una app no abre una base más nueva que ella.
5. Contarlo en el CHANGELOG y, si es un fallo de seguridad, en un aviso de la pestaña *Security*.

## Integración continua

En cada push, en cada pull request y una vez por semana sobre `main`,
[GitHub Actions](.github/workflows/ci.yml) corre las pruebas y detekt
del núcleo y de escritorio en Windows, macOS y Linux; las pruebas, detekt, lint y el release de
Android; y las pruebas instrumentadas de Android en un emulador con API 26 y con API 36. detekt
comprueba también el formato que fija `.editorconfig` (`./gradlew detekt --auto-correct` lo
arregla solo). Todos esos checks, y CodeQL, son obligatorios para fusionar en `main`; OSV-Scanner no.

- [CodeQL](.github/workflows/codeql.yml) analiza el código cada semana y en cada cambio.
- [OSV-Scanner](.github/workflows/vigilancia.yml) busca vulnerabilidades conocidas en todas las
  dependencias, transitivas incluidas, leyendo los `verification-metadata.xml`: el grafo de
  dependencias de GitHub no ve las de Gradle, así que las alertas de Dependabot no las cubren. No
  impide fusionar: una vulnerabilidad recién publicada no la trae el cambio que se está revisando. Las
  que encuentra aparecen en la pestaña *Security*. Las que se aceptan —hoy, solo las de herramientas
  de build que no llegan a ninguna app— están en
  [boveda-android/gradle/osv-scanner.toml](boveda-android/gradle/osv-scanner.toml), cada una con su
  motivo y una fecha de caducidad.
- [Dependabot](.github/dependabot.yml) propone cada semana **un solo PR** con todos los parches y
  versiones menores de las tres builds, y uno aparte por cada versión mayor.
  [dependabot-sumas.yml](.github/workflows/dependabot-sumas.yml) le añade las sumas de las
  dependencias nuevas, y [dependabot-automerge.yml](.github/workflows/dependabot-automerge.yml) lo
  fusiona solo si todos los checks obligatorios pasan, es decir, si las dos apps compilan y pasan sus
  pruebas. Las versiones mayores se revisan a mano. Al fusionar un PR, GitHub borra su rama.

### Dependencias verificadas

Gradle comprueba la suma SHA-256 de su propia distribución (`distributionSha256Sum` en
`gradle-wrapper.properties`) y la de cada dependencia contra `gradle/verification-metadata.xml`
de cada app. Una dependencia nueva o actualizada hace fallar la build hasta anotar su suma.

En los PR de Dependabot lo hace el CI ([dependabot-sumas.yml](.github/workflows/dependabot-sumas.yml)):
regenera las sumas en un job sin permisos de escritura, comprueba con
[solo-componentes.py](.github/scripts/solo-componentes.py) que la build solo añadió sumas (ni tocó
la configuración de la verificación ni cambió una suma que ya existía) y las sube al PR. Las sumas
nuevas se aceptan sin revisión humana: es la confianza en la primera descarga, desde Maven Central
y Google Maven por HTTPS. A partir de ahí quedan fijadas.

Para una dependencia que se añade a mano, se regeneran en local:

```bash
cd boveda-desktop && ./gradlew --write-verification-metadata sha256 --refresh-dependencies --no-configuration-cache help checkRuntime createDistributable
```

```bash
cd boveda-android && ./gradlew --write-verification-metadata sha256 --refresh-dependencies --no-configuration-cache help :app:assembleRelease :app:assembleDebug :app:compileDebugUnitTestKotlin :app:assembleDebugAndroidTest :app:lintDebug :app:detekt
```

En escritorio hacen falta `checkRuntime` y `createDistributable`: empaquetar resuelve
dependencias que nada más pide, y sin ellas la suma que falta solo aparece al publicar. Las dos
opciones de refresco tampoco sobran. Con la caché de Gradle caliente, Gradle reutiliza los
descriptores que ya tiene y no vuelve a pedir los `.pom` padre, así que sus sumas no se anotan; y
con la caché de configuración, se salta resoluciones que solo ocurren al configurar. En las dos, la
build pasa en local y falla en el CI, que empieza siempre con la caché vacía.

Las dos builds anotan las sumas de las tres plataformas aunque se generen en una sola: las
librerías nativas de Compose en escritorio (configuración `todasLasPlataformas`) y `aapt2` en
Android (`aapt2TodasLasPlataformas`). Así el archivo generado en Windows sirve en el CI de Linux, y
el que genera el CI sirve en Windows y macOS.

Si se quita una dependencia, sus entradas se quedan en el archivo. Para limpiarlo, se borra y se
vuelve a generar con los mismos comandos, conservando el bloque `<configuration>` del original.

Antes de subir el archivo regenerado, conviene revisar en el diff que solo cambien las
dependencias que se querían cambiar.

## Licencia

[MIT](LICENSE). Las licencias de los componentes de terceros están en Ajustes → Licencias de
cada app. Para reportar un fallo de seguridad, ver [SECURITY.md](SECURITY.md).
