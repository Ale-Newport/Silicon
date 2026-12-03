plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "silicon"
include("silicon-core", "silicon-cli", "silicon-app", "silicon-bench")
