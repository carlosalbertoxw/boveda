// La lista de lo que lleva dentro cada app (SBOM), en CycloneDX: sirve para buscar en
// ella una vulnerabilidad sin tener que abrir el instalador. Sale de lo que Gradle
// resuelve de verdad para el release, no de lo que se declara, y sin plugins de mas.
import groovy.json.JsonOutput

val esAndroid = file("src/main/AndroidManifest.xml").exists()
// En escritorio, lo comun y la libreria nativa de cada sistema. Manda la primera, que es
// lo que se empaqueta; de la segunda solo se toma lo que la primera no trae.
val configuraciones =
    if (esAndroid) listOf("releaseRuntimeClasspath") else listOf("runtimeClasspath", "todasLasPlataformas")

abstract class Sbom : DefaultTask() {
    @get:Input
    abstract val app: Property<String>

    @get:Input
    abstract val version: Property<String>

    /** Cada uno como "grupo:nombre:version". */
    @get:Input
    abstract val componentes: SetProperty<String>

    @get:OutputFile
    abstract val archivo: RegularFileProperty

    @TaskAction
    fun escribe() {
        val lista = componentes.get().sorted()
        check(lista.isNotEmpty()) { "No se resolvio ninguna dependencia" }
        val documento = mapOf(
            "bomFormat" to "CycloneDX",
            "specVersion" to "1.6",
            "version" to 1,
            "metadata" to mapOf(
                "component" to mapOf("type" to "application", "name" to app.get(), "version" to version.get())
            ),
            "components" to lista.map {
                val (grupo, nombre, numero) = it.split(":")
                val purl = "pkg:maven/$grupo/$nombre@$numero"
                mapOf(
                    "type" to "library",
                    "bom-ref" to purl,
                    "group" to grupo,
                    "name" to nombre,
                    "version" to numero,
                    "purl" to purl
                )
            }
        )
        archivo.get().asFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(documento)) + "\n")
    }
}

val versionPublicada = java.util.Properties().apply {
    rootProject.file("../version.properties").inputStream().use { load(it) }
}.getProperty("version")
val nombreApp = if (esAndroid) "boveda-android" else "boveda-escritorio"

tasks.register<Sbom>("sbom") {
    description = "Escribe en build/sbom la lista de componentes que lleva la app."
    group = "distribution"
    app.set(nombreApp)
    version.set(versionPublicada)
    archivo.set(layout.buildDirectory.file("sbom/$nombreApp-$versionPublicada.cdx.json"))
    val listas = configuraciones.map { nombre ->
        provider { configurations.getByName(nombre) }
            .flatMap { it.incoming.resolutionResult.rootComponent }
            .map(::modulos)
    }
    componentes.set(listas.reduce { uno, otro -> uno.zip(otro) { a, b -> b + a } }.map { it.values })
}

/** Todo lo que cuelga de [raiz], como "grupo:nombre" -> "grupo:nombre:version". */
fun modulos(raiz: ResolvedComponentResult): Map<String, String> {
    val vistos = linkedSetOf<ResolvedComponentResult>()
    fun visita(componente: ResolvedComponentResult) {
        if (!vistos.add(componente)) return
        componente.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { visita(it.selected) }
    }
    visita(raiz)
    return vistos.map { it.id }.filterIsInstance<ModuleComponentIdentifier>()
        // Los -bom solo dicen versiones: no van en la app.
        .filterNot { it.module.endsWith("-bom") }
        .associate { "${it.group}:${it.module}" to "${it.group}:${it.module}:${it.version}" }
}
