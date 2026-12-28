pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
    // Las versiones de las tres builds, en un solo archivo.
    versionCatalogs {
        create("libs") {
            from(files("../boveda-android/gradle/libs.versions.toml"))
        }
    }
}

// Este nombre es tambien la coordenada que usan las apps
// ("com.carlosalbertoxw.boveda:boveda-nucleo"): Gradle la sustituye por este
// proyecto al incluirlo con includeBuild, sin publicar nada en ningun lado.
rootProject.name = "boveda-nucleo"
