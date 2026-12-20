"""Comprueba que un verification-metadata.xml regenerado solo cambie sumas.

El workflow de Dependabot regenera gradle/verification-metadata.xml con una
build que ejecuta codigo de las dependencias nuevas. Ese codigo podria escribir
en el archivo lo que quisiera; lo peligroso no es una suma de mas, sino tocar la
<configuration>: apagar verify-metadata, confiar en cualquier artefacto con
<trusted-artifacts> o en cualquier llave con <trusted-keys>. Este script falla
si la configuracion del archivo nuevo no es exactamente la del actual, y si
alguna suma que ya existia cambio de valor (una version publicada no cambia de
bytes: si su suma cambia, algo va mal).

Uso: python3 solo-componentes.py <actual.xml> <regenerado.xml>
Lo ejecuta el workflow desde la rama base, nunca desde la del PR.
"""

import sys
import xml.etree.ElementTree as ET

NS = "{https://schema.gradle.org/dependency-verification}"


def canonica(elemento):
    """El elemento como texto comparable, sin espacios ni orden de atributos."""
    for nodo in elemento.iter():
        nodo.text = (nodo.text or "").strip() or None
        nodo.tail = None
        nodo.attrib = dict(sorted(nodo.attrib.items()))
    return ET.tostring(elemento, encoding="unicode")


def sumas(raiz):
    """(grupo, nombre, version, archivo, algoritmo) -> valor de cada suma."""
    resultado = {}
    componentes = raiz.find(NS + "components")
    if componentes is None:
        return resultado
    for componente in componentes.findall(NS + "component"):
        clave = (componente.get("group"), componente.get("name"), componente.get("version"))
        for artefacto in componente.findall(NS + "artifact"):
            for suma in artefacto:
                algoritmo = suma.tag.replace(NS, "")
                resultado[clave + (artefacto.get("name"), algoritmo)] = suma.get("value")
    return resultado


def main(actual_ruta, nuevo_ruta):
    actual = ET.parse(actual_ruta).getroot()
    nuevo = ET.parse(nuevo_ruta).getroot()

    configuracion_actual = actual.find(NS + "configuration")
    configuracion_nueva = nuevo.find(NS + "configuration")
    if configuracion_actual is None or configuracion_nueva is None:
        sys.exit(f"{nuevo_ruta}: falta el bloque <configuration>")
    if canonica(configuracion_actual) != canonica(configuracion_nueva):
        sys.exit(f"{nuevo_ruta}: la build cambio la <configuration> de la verificacion; no se sube")

    previas = sumas(actual)
    nuevas = sumas(nuevo)
    cambiadas = [clave for clave, valor in previas.items() if clave in nuevas and nuevas[clave] != valor]
    if cambiadas:
        lista = "\n".join("  " + ":".join(c) for c in cambiadas)
        sys.exit(f"{nuevo_ruta}: cambio la suma de artefactos que ya estaban verificados:\n{lista}")

    print(f"{nuevo_ruta}: {len(nuevas) - len(previas)} sumas nuevas, configuracion intacta")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
