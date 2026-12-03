subprojects {
    apply(plugin = "java")
    group = "io.github.alenewport.silicon"
    version = rootProject.version

    repositories { mavenCentral() }

    extensions.configure<JavaPluginExtension> {
        toolchain { languageVersion = JavaLanguageVersion.of(25) }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release = 25
        options.compilerArgs.addAll(listOf("-Xlint:all,-serial,-processing", "-Werror"))
    }

    dependencies {
        "testImplementation"(platform("org.junit:junit-bom:5.14.5"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testImplementation"("net.jqwik:jqwik:1.9.3")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        maxHeapSize = "2g"
        testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }
}
