import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.detekt)
}

// Las credenciales de firma viven en keystore.properties, fuera del control de
// versiones (ver .gitignore). Si el archivo no esta, la build sigue funcionando
// y el release queda sin firmar en vez de romperse: asi clonar y compilar no
// exige tener el keystore.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

// La version vive en version.properties, en la raiz del repositorio, y la
// comparten las dos apps. El versionCode sale de ella (1.2.3 -> 10203): Android
// solo instala una actualizacion encima si este numero sube.
val versionApp: String = Properties().apply {
    rootProject.file("../version.properties").inputStream().use { load(it) }
}.getProperty("version")
val (mayor, menor, parche) = versionApp.split(".").map { it.toInt() }

android {
    namespace = "com.carlosalbertoxw.boveda"
    // Compose 1.13 (foundation, animation y ui) pide compilar contra la 37.1,
    // la primera version menor de Android 17: AGP rechaza la build si el
    // compileSdk se queda por debajo. Compilar contra una API mas nueva solo
    // deja usarla; no cambia el comportamiento de la app en el telefono. Eso lo
    // decide el targetSdk, que se queda en 36 hasta probar en un dispositivo
    // los cambios de comportamiento de Android 17.
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.carlosalbertoxw.boveda"
        // 26 es el piso real: por debajo no hay Keystore con GCM ni
        // PBKDF2WithHmacSHA256, que son la base del cifrado de la boveda.
        minSdk = 26
        targetSdk = 36
        versionCode = mayor * 10_000 + menor * 100 + parche
        versionName = versionApp

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        // Solo se empaquetan los recursos en espanol: la app esta escrita en
        // ese idioma y arrastrar el resto solo engorda el APK.
        localeFilters += listOf("es")
    }

    signingConfigs {
        if (keystoreProperties.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                // v1 (JAR signing) solo hace falta por debajo de API 24 y aqui
                // el minSdk es 26; v2/v3 verifican el APK completo y v3 permite
                // rotar la clave sin perder la identidad de la app.
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // Null cuando no hay keystore.properties: el APK sale sin firmar.
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            // Que el release NO sea depurable es parte del modelo de amenazas:
            // con android:debuggable un atacante con el telefono desbloqueado
            // se engancha al proceso y lee la frase de la boveda en memoria.
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // Los esquemas exportados viajan como assets de las pruebas instrumentadas:
    // es de donde MigrationTestHelper saca la version 1 para construirla tal y
    // como era antes de migrar.
    sourceSets.getByName("androidTest").assets.directories.add("$projectDir/schemas")

    // El respaldo de referencia escrito con Node vive en el nucleo. Las pruebas
    // de la JVM lo leen tambien aqui, con el org.json de Android, y las
    // instrumentadas lo leen en el telefono, con su proveedor de PBKDF2.
    sourceSets.getByName("test").resources.directories.add("$rootDir/../boveda-nucleo/src/test/resources")
    sourceSets.getByName("androidTest").assets.directories.add("$rootDir/../boveda-nucleo/src/test/resources")

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// La misma configuracion de detekt para las tres builds, en la raiz del
// repositorio: los descuidos que una herramienta senala gratis —un import sin
// usar, un nombre totalmente cualificado a mitad de archivo— no se acumulan.
detekt {
    buildUponDefaultConfig = true
    config.setFrom(files("$rootDir/../config/detekt.yml"))
    source.setFrom(files("src/main/java", "src/test/java", "src/androidTest/java"))
}

// AGP descarga aapt2 solo para el sistema en el que corre la build. Esta
// configuracion no se usa para compilar: existe para que
// `--write-verification-metadata` anote las sumas de las tres variantes, igual
// que `todasLasPlataformas` en escritorio. Sin ella, el archivo generado en el
// CI (Linux) haria fallar la verificacion en Windows y macOS, y al reves.
//
// La version de aapt2 es la de AGP mas un numero de compilacion que AGP lleva
// dentro, en un recurso interno. Si una version futura lo mueve, se avisa y la
// build sigue: la verificacion fallaria despues con un mensaje claro.
val aapt2TodasLasPlataformas: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val versionAapt2: String? = com.android.build.api.dsl.ApplicationExtension::class.java.classLoader
    .getResourceAsStream("com/android/build/gradle/internal/res/aapt2_version.properties")
    ?.use { Properties().apply { load(it) }.getProperty("aapt2Version") }
    ?.let { "${libs.versions.agp.get()}-$it" }
if (versionAapt2 == null) {
    logger.warn("No se encontro la version de aapt2 dentro de AGP: sus sumas solo se anotaran para este sistema.")
} else {
    dependencies {
        listOf("linux", "osx", "windows").forEach { sistema ->
            aapt2TodasLasPlataformas("com.android.tools.build:aapt2:$versionAapt2:$sistema")
        }
    }
}

// Que lleva dentro lo que se publica: ./gradlew :app:sbom
apply(from = "../../config/sbom.gradle.kts")

dependencies {
    // Cripto, formato del respaldo, fusion y papelera: el mismo codigo que usa
    // la app de escritorio.
    implementation(libs.boveda.nucleo)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    // Observa el ciclo de vida del proceso completo, no el de una Activity:
    // es lo que permite bloquear la boveda al irse la app a segundo plano.
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.navigation.compose)
    // La misma version de kotlinx-serialization que pide room-testing: ver
    // libs.versions.toml.
    implementation(libs.kotlinx.serialization.core)

    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.biometric)
    // Explicito porque la app usa FragmentActivity directamente; sin el,
    // quedaria el fragment de 2023 que trae biometric. Ver libs.versions.toml.
    implementation(libs.androidx.fragment)
    // El tema de la app hereda de Theme.AppCompat porque BiometricPrompt
    // infla su dialogo de huella con vistas de AppCompat en API 26-27.
    implementation(libs.androidx.appcompat)
    implementation(libs.sqlcipher.android)

    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)

    detektPlugins(libs.detekt.formatting)

    // Las pruebas instrumentadas recorren el ciclo completo de la boveda contra
    // SQLCipher de verdad, que es lo que no se puede hacer en la JVM, y las de
    // PantallasTest manejan la app entera con compose-ui-test. No hace falta
    // ui-test-manifest: se lanza MainActivity, no una actividad vacia.
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    // Solo para MigrationTestHelper: migrar la base es lo unico de esta app que
    // puede perder datos del usuario en silencio, asi que se prueba de verdad.
    androidTestImplementation(libs.androidx.room.testing)
}
