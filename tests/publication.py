"""Compare the staged packages with the assembled jars a release must publish."""

import sys
from io import BytesIO
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZipFile

POM = "{http://maven.apache.org/POM/4.0.0}"


def staged(repository, artifact, version, suffix):
    directory = repository / "org/assemblyengine" / artifact / version
    return (directory / f"{artifact}-{version}{suffix}").read_bytes()


def manifest_version(jar):
    with ZipFile(BytesIO(jar)) as archive:
        manifest = archive.read("META-INF/MANIFEST.MF").decode()
    attributes = dict(line.split(": ", 1) for line in manifest.splitlines() if line)
    return attributes.get("Implementation-Version")


def compile_dependencies(pom):
    return {
        dependency.findtext(POM + "artifactId")
        for dependency in ElementTree.fromstring(pom).iter(POM + "dependency")
        if dependency.findtext(POM + "scope") == "compile"
    }


def verify(repository, version, component_jar, authoring_jar):
    component = staged(repository, "earthworks", version, ".jar")
    authoring = staged(repository, "earthworks-authoring", version, ".jar")
    assert component == component_jar.read_bytes(), "the staged component differs from the built jar"
    assert authoring == authoring_jar.read_bytes(), "the staged authoring jar differs from the built jar"
    with ZipFile(BytesIO(component)) as archive:
        nested = archive.read("META-INF/assembly/authoring.jar")
    assert authoring == nested, "the staged authoring jar differs from the one the component ships"

    for jar in (component, authoring):
        assert manifest_version(jar) == version, manifest_version(jar)
    for classifier in ("-sources.jar", "-javadoc.jar"):
        assert staged(repository, "earthworks-authoring", version, classifier)
    pom = staged(repository, "earthworks-authoring", version, ".pom")
    assert compile_dependencies(pom) == {"extension-api", "authoring-api"}, pom
    print("Staged packages match the assembled jars at version", version)


if __name__ == "__main__":
    repository, version, component_jar, authoring_jar = sys.argv[1:]
    verify(Path(repository), version, Path(component_jar), Path(authoring_jar))
