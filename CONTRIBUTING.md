# Cómo contribuir

Los fallos y las ideas van en un issue. **Los fallos de seguridad, no:** ver [SECURITY.md](SECURITY.md).
Antes de escribir algo grande, conviene abrir un issue para acordar el enfoque.

## Preparar el equipo

Hace falta un JDK 21 y, para Android, Android Studio con su SDK. Cómo construir y probar cada app está en
su README: [Android](boveda-android/README.md) y [escritorio](boveda-desktop/README.md). Para no tocar tu
bóveda de verdad, corre la de escritorio con otra carpeta:

```bash
cd boveda-desktop && JAVA_TOOL_OPTIONS="-Dboveda.datos=datos-prueba" ./gradlew run
```

## Antes de abrir un pull request

Todo cambio entra en `main` por un pull request, también los del autor: GitHub no acepta subidas directas.
Esto es lo mismo que corre el CI, y tiene que pasar para fusionar:

```bash
cd boveda-desktop && ./gradlew :boveda-nucleo:test :boveda-nucleo:detekt test detekt
```

```bash
cd boveda-android && ./gradlew :app:testDebugUnitTest :app:detekt :app:lintDebug :app:assembleRelease
```

Las pruebas instrumentadas de Android (`:app:connectedDebugAndroidTest`) piden un emulador. Si no tienes,
las corre el CI. Si lo que falla es el formato, `./gradlew detekt --auto-correct` arregla casi todo.

## Cómo se escribe aquí

- **Lo que las dos apps tengan que hacer igual va en `boveda-nucleo/`**, con su prueba.
- El código, los comentarios y los nombres de las pruebas van en español; los comentarios del código, sin
  acentos. Un comentario explica el porqué, no lo que ya dice el código.
- Los textos de la interfaz viven en `Textos.kt` (escritorio) y `strings.xml` (Android). Un mismo texto
  dice lo mismo en las dos.
- Todo cambio que note quien usa la app se anota en el [CHANGELOG](CHANGELOG.md), en *Sin publicar*.

## Con más cuidado

- **El formato del respaldo.** Un archivo exportado hoy tiene que poder abrirse siempre. Si cambia, sube
  su versión, se siguen leyendo las anteriores y se anota en el CHANGELOG.
- **La estructura de la base.** Cada cambio lleva su migración en las dos apps, y su prueba. Nunca una
  migración destructiva.
- **Los mensajes de la sincronización.** Al cambiarlos sube `VERSION_PROTOCOLO`
  ([docs/sincronizacion.md](docs/sincronizacion.md)).
- **Las dependencias.** Pocas y justificadas. Las versiones están en
  [libs.versions.toml](boveda-android/gradle/libs.versions.toml), y las sumas se regeneran como explica el
  [README](README.md#dependencias-verificadas).
- **Nunca** contraseñas reales, respaldos propios ni llaves de firma, tampoco en pruebas o capturas.

Al enviar un cambio aceptas que se publique bajo la licencia [MIT](LICENSE) del proyecto.
