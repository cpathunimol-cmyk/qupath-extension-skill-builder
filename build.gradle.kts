plugins {
    id("com.gradleup.shadow") version "9.6.1"
    id("qupath-conventions")
}

qupathExtension {
    name = "qupath-extension-skill-builder"
    group = "io.github.qupath"
    version = "0.1.3"
    description = "QuPath Skill Builder: build skills for QuPath LLM Assistant and fill them from web pages, documents and QuPath images"
    automaticModule = "io.github.qupath.extension.skillbuilder"
}

dependencies {
    shadow(libs.bundles.qupath)
    shadow(libs.bundles.logging)
    shadow(libs.qupath.fxtras)
    // Bundled into the extension jar (QuPath doesn't ship them)
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("org.apache.pdfbox:pdfbox:3.0.4") {
        exclude(group = "commons-logging")
    }
}

// QuPath's classpath can carry other copies of these libraries (e.g. the OMERO extension's optional dependencies ship
// PDFBox 2.0.8), and those would win over the bundled ones: NoSuchMethodError. Moving ours to private package names
// makes the extension independent of whatever else is installed.
tasks.shadowJar {
    relocate("org.apache.pdfbox", "qupath.ext.skillbuilder.lib.pdfbox")
    relocate("org.apache.fontbox", "qupath.ext.skillbuilder.lib.fontbox")
    relocate("org.jsoup", "qupath.ext.skillbuilder.lib.jsoup")
}
