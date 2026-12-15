plugins {
    id("com.gradleup.shadow") version "8.3.5"
    id("qupath-conventions")
}

qupathExtension {
    name = "qupath-extension-skill-builder"
    group = "io.github.qupath"
    version = "0.1.0"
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
