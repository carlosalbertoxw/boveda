import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.time.Year
import java.util.Properties
import javax.inject.Inject

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
    alias(libs.plugins.detekt)
}

// La version vive en version.properties, en la raiz del repositorio, y la
// comparten las dos apps. El instalador .msi solo reemplaza la instalacion
// anterior si este numero sube.
val versionApp: String = Properties().apply {
    rootProject.file("../version.properties").inputStream().use { load(it) }
}.getProperty("version")

group = "com.carlosalbertoxw.boveda"
version = versionApp

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // Cripto, formato del respaldo, fusion y papelera: el mismo codigo que usa
    // la app de Android.
    implementation(libs.boveda.nucleo)

    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    // Da un Dispatchers.Main atado al hilo de eventos de Swing, que es donde
    // corre Compose en escritorio.
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.json)
    implementation(libs.jna.platform)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // Pruebas de la interfaz que corren en la JVM, sin ventana visible.
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.uiTest)

    detektPlugins(libs.detekt.formatting)
}

// Compose trae una libreria nativa distinta por sistema, y la build solo
// descarga la del sistema donde corre. Esta configuracion no se usa para nada
// mas que para que `--write-verification-metadata` anote las sumas de las de
// todos los sistemas: sin ella, el archivo generado en Windows haria fallar la
// verificacion en los runners de macOS y Linux del CI.
val todasLasPlataformas: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    todasLasPlataformas(compose.desktop.linux_x64)
    todasLasPlataformas(compose.desktop.linux_arm64)
    todasLasPlataformas(compose.desktop.macos_x64)
    todasLasPlataformas(compose.desktop.macos_arm64)
    todasLasPlataformas(compose.desktop.windows_x64)
}

// Que lleva dentro lo que se publica: ./gradlew sbom
apply(from = "../config/sbom.gradle.kts")

// El respaldo de referencia escrito con Node vive en el nucleo;
// FlujoRespaldoTest tambien lo importa contra la base real.
sourceSets.test {
    resources.srcDir("../boveda-nucleo/src/test/resources")
}

// La misma configuracion de detekt para las tres builds, en la raiz del repositorio.
detekt {
    buildUponDefaultConfig = true
    config.setFrom(files("../config/detekt.yml"))
    source.setFrom(files("src/main/kotlin", "src/test/kotlin"))
}

// Donde se instala en Windows, dentro de %LOCALAPPDATA%. Nunca la carpeta de los
// datos, que es "Boveda": al desinstalar, el .msi de jpackage borra su carpeta
// entera, con todo lo que haya dentro. InstalacionTest vigila que no coincidan.
val carpetaDeInstalacion = "BovedaApp"

// La 1.0.0 si se instalaba en la carpeta de los datos. Actualizar la desinstala, y
// con ella se iria la boveda. Su desinstalador lee del registro que carpeta tiene
// que borrar: antes de que corra, el instalador nuevo le deja apuntada solo la
// subcarpeta "app". Si no lo consigue, la instalacion se detiene sin tocar nada.
//
// Despues quita "app" y "runtime". Windows deja ahi las librerias de Java si hay
// otra app hecha con jpackage, porque todas les ponen los mismos identificadores.
val accionesDelInstalador = """
    <Property Id="BOVEDA_JUNTO_A_LOS_DATOS" Secure="yes">
      <RegistrySearch Id="BuscaLa100" Root="HKCU" Key="Software\carlosalbertoxw\Boveda\1.0.0"
        Name="RM_RF48431AECBD69377EA800D62616352F20" Type="raw"/>
    </Property>
    <CustomAction Id="PreparaSalvarDatos" Property="WixQuietExec64CmdLine"
      Value="&quot;[System64Folder]reg.exe&quot; add &quot;HKCU\Software\carlosalbertoxw\Boveda\1.0.0&quot; /v RM_RF48431AECBD69377EA800D62616352F20 /t REG_SZ /d &quot;[LocalAppDataFolder]Boveda\app&quot; /f"/>
    <CustomAction Id="SalvaDatos" BinaryKey="WixCA" DllEntry="WixQuietExec64" Execute="immediate" Return="check"/>
    <CustomAction Id="PreparaQuitarRestos" Property="WixQuietExec64CmdLine"
      Value="&quot;[System64Folder]cmd.exe&quot; /c rd /s /q &quot;[LocalAppDataFolder]Boveda\app&quot; &quot;[LocalAppDataFolder]Boveda\runtime&quot;"/>
    <CustomAction Id="QuitaRestos" BinaryKey="WixCA" DllEntry="WixQuietExec64" Execute="immediate" Return="ignore"/>
"""
val secuenciaDelInstalador = """
      <Custom Action="PreparaSalvarDatos" Before="SalvaDatos">BOVEDA_JUNTO_A_LOS_DATOS</Custom>
      <Custom Action="SalvaDatos" Before="RemoveExistingProducts">BOVEDA_JUNTO_A_LOS_DATOS</Custom>
      <Custom Action="PreparaQuitarRestos" After="RemoveExistingProducts">BOVEDA_JUNTO_A_LOS_DATOS</Custom>
      <Custom Action="QuitaRestos" After="PreparaQuitarRestos">BOVEDA_JUNTO_A_LOS_DATOS</Custom>
"""

interface Procesos {
    @get:Inject
    val procesos: ExecOperations
}

// El plugin de Compose no deja darle a jpackage una plantilla propia: vacia la
// carpeta de recursos justo antes de llamarlo. Asi que, cuando termina, se repite su
// misma llamada cambiando solo esa carpeta. La plantilla es la del JDK que empaqueta,
// con lo de arriba dentro; si un JDK nuevo la cambia y no encaja, la build falla.
tasks.withType<AbstractJPackageTask>().matching { it.name in setOf("packageMsi", "packageExe") }.configureEach {
    val procesos = objects.newInstance<Procesos>().procesos
    val argumentos = layout.buildDirectory.file("compose/tmp/$name.args.txt")
    val recursos = layout.buildDirectory.dir("compose/tmp/$name-plantilla")
    val salida = destinationDir
    val wix = wixToolsetDir
    val (acciones, secuencia) = accionesDelInstalador to secuenciaDelInstalador
    inputs.property("instalador", acciones + secuencia)
    doLast {
        val original = Files.readString(
            FileSystems.getFileSystem(URI("jrt:/"))
                .getPath("modules/jdk.jpackage/jdk/jpackage/internal/resources/main.wxs")
        ).replace("\r\n", "\n")
        val anclas = listOf("    <UIRef Id=\"JpUI\"/>\n", "      <RemoveExistingProducts Before=\"CostInitialize\"/>\n")
        anclas.forEach {
            check(original.split(it).size == 2) { "La plantilla de jpackage cambio y ya no tiene: $it" }
        }
        val plantilla = original
            .replace(anclas[0], acciones + anclas[0])
            .replace(anclas[1], anclas[1] + secuencia)
        recursos.get().asFile.apply { mkdirs() }.resolve("main.wxs").writeText(plantilla)

        // Lo que acaba de salir sin la proteccion no puede quedar ahi si lo que sigue falla.
        salida.get().asFile.listFiles().orEmpty().forEach { it.delete() }
        procesos.exec {
            executable = File(System.getProperty("java.home"), "bin/jpackage.exe").path
            args("@${argumentos.get().asFile.path}", "--resource-dir", recursos.get().asFile.path)
            environment("PATH", wix.get().asFile.path + File.pathSeparator + System.getenv("PATH").orEmpty())
        }
    }
}

// La app sin instalador: la misma carpeta con su runtime que va dentro de los
// instaladores, en un solo archivo. Se descomprime donde sea y se abre.
val nombrePortable = run {
    val sistema = System.getProperty("os.name").lowercase()
    val arquitectura = if (System.getProperty("os.arch") in setOf("aarch64", "arm64")) "arm64" else "x64"
    when {
        "win" in sistema && "darwin" !in sistema -> "Boveda-$versionApp-portable-windows-$arquitectura.zip"
        "mac" in sistema || "darwin" in sistema -> "Boveda-$versionApp-portable-macos-$arquitectura.zip"
        else -> "boveda-$versionApp-portable-linux-$arquitectura.tar.gz"
    }
}

val carpetaPortable = layout.buildDirectory.dir("compose/binaries/main/portable")
// Donde la deja createDistributable.
val appSinInstalar = layout.buildDirectory.dir("compose/binaries/main/app")

if (nombrePortable.contains("macos")) {
    // Con ditto y no con la tarea Zip: el .app lleva enlaces simbolicos, permisos
    // y una firma local que Gradle no conserva, y sin ellos macOS no lo abre.
    tasks.register<Exec>("packagePortable") {
        val origen = appSinInstalar.map { it.dir("Boveda.app").asFile.path }
        val destino = carpetaPortable.map { it.file(nombrePortable).asFile }
        inputs.dir(origen)
        outputs.file(destino)
        commandLine("ditto", "-c", "-k", "--keepParent")
        argumentProviders.add { listOf(origen.get(), destino.get().path) }
    }
} else {
    val empaqueta: AbstractArchiveTask.() -> Unit = {
        from(appSinInstalar)
        destinationDirectory.set(carpetaPortable)
        archiveFileName.set(nombrePortable)
        // En Linux el lanzador y el runtime tienen que seguir siendo ejecutables.
        useFileSystemPermissions()
    }
    if (nombrePortable.endsWith(".zip")) {
        tasks.register<Zip>("packagePortable", empaqueta)
    } else {
        tasks.register<Tar>("packagePortable") {
            compression = Compression.GZIP
            empaqueta()
        }
    }
}
tasks.named("packagePortable") {
    group = "compose desktop"
    description = "La app sin instalador, comprimida, para el sistema donde corre la build."
    // Por su nombre: el plugin de Compose la registra despues de leer este archivo.
    dependsOn("createDistributable")
}

tasks.test {
    // PBKDF2 con 600 000 iteraciones por intento: algunas pruebas lo pagan de
    // verdad, y en paralelo se comen la CPU sin terminar antes.
    maxParallelForks = 1
    systemProperty("boveda.instalacion", carpetaDeInstalacion)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

compose.desktop {
    application {
        mainClass = "com.carlosalbertoxw.boveda.MainKt"

        jvmArgs += listOf("-Dfile.encoding=UTF-8")

        buildTypes.release.proguard {
            // ProGuard renombra lo que JNA busca por reflexion y rompe la
            // proteccion contra capturas sin dar ningun error visible.
            isEnabled.set(false)
        }

        nativeDistributions {
            targetFormats(
                TargetFormat.Msi,
                TargetFormat.Exe,
                TargetFormat.Dmg,
                TargetFormat.Deb,
                TargetFormat.Rpm
            )
            // Sin tilde: WiX y algunos empaquetadores de Linux no aceptan
            // caracteres fuera de ASCII en el nombre del paquete. La ventana y
            // el menu si dicen "Bóveda".
            packageName = "Boveda"
            packageVersion = versionApp
            description = "Gestor de contraseñas local"
            vendor = "carlosalbertoxw"
            // El año en que se empaqueta: queda fijo en las propiedades de cada
            // instalador, pero no hay que tocarlo cada enero.
            copyright = "© ${Year.now().value} carlosalbertoxw"

            // Lo que `./gradlew suggestRuntimeModules` detecta por encima de los
            // modulos base: el runtime empaquetado no lleva el JDK entero.
            // AES-GCM y PBKDF2 vienen en java.base, sin proveedores extra.
            // jdk.httpserver es el servidor de la app principal, y jdk.crypto.ec, las
            // curvas elipticas con las que se cifra la conexion.
            modules("java.instrument", "jdk.unsupported", "jdk.httpserver", "jdk.crypto.ec")

            windows {
                menuGroup = "Bóveda"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                installationPath = carpetaDeInstalacion
                // Fijo para siempre: es lo que permite que un .msi nuevo
                // actualice la instalacion anterior en vez de duplicarla.
                upgradeUuid = "6b0f3c1e-2d5a-4a8e-9c7b-3f1e8d2a5b64"
                iconFile.set(project.file("iconos/boveda.ico"))
            }
            macOS {
                bundleID = "com.carlosalbertoxw.boveda"
                iconFile.set(project.file("iconos/boveda.icns"))
            }
            linux {
                packageName = "boveda"
                iconFile.set(project.file("iconos/boveda.png"))
            }
        }
    }
}
