plugins { application }

val fxVersion = "25.0.5"
val fxPlatform: String = run {
    val os = System.getProperty("os.name").lowercase()
    val arm = System.getProperty("os.arch").let { it == "aarch64" || it == "arm64" }
    when {
        os.contains("mac") -> if (arm) "mac-aarch64" else "mac"
        os.contains("win") -> "win"
        else -> if (arm) "linux-aarch64" else "linux"
    }
}

dependencies {
    implementation(project(":silicon-core"))
    for (m in listOf("base", "graphics", "controls", "swing")) {
        implementation("org.openjfx:javafx-$m:$fxVersion:$fxPlatform")
    }
    implementation("org.fxmisc.richtext:richtextfx:0.11.7")
    testImplementation("org.testfx:testfx-junit5:4.0.18")
    testImplementation("org.hamcrest:hamcrest:2.1") // FxRobot signatures reference Matcher
}

application {
    mainClass = "io.github.alenewport.silicon.app.Launcher"
    applicationName = "Silicon"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("testfx.robot", "glass")
}

// Native packages via the JDK's jpackage: a self-contained app with a bundled runtime and two
// launchers (the desktop app and the CLI as `silicon-cli`, since `silicon` would clash with `Silicon` on case-insensitive file systems). -PpackageType=app-image (default), dmg, deb or msi.
tasks.register<Exec>("jpackage") {
    group = "distribution"
    description = "Builds a native Silicon package with jpackage."
    dependsOn("installDist", ":silicon-cli:installDist")
    val input = layout.buildDirectory.dir("jpackage/input")
    val dest = layout.buildDirectory.dir("jpackage/out")
    val jpackage = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
        .map { it.metadata.installationPath.file("bin/jpackage").asFile.absolutePath }
    val appLib = layout.buildDirectory.dir("install/Silicon/lib")
    val cliLib = project(":silicon-cli").layout.buildDirectory.dir("install/silicon/lib")
    val cliProps = layout.buildDirectory.file("jpackage/silicon-cli.properties")
    val type = providers.gradleProperty("packageType").orElse("app-image")
    // jpackage on macOS rejects versions starting with 0; the real version stays in the jar manifests.
    val appVersion = version.toString().removeSuffix("-SNAPSHOT").let { if (it.startsWith("0.")) "1." + it.removePrefix("0.") else it }
    val os = System.getProperty("os.name").lowercase()
    doFirst {
        val inDir = input.get().asFile
        inDir.deleteRecursively()
        inDir.mkdirs()
        dest.get().asFile.deleteRecursively()
        for (lib in listOf(appLib, cliLib)) lib.get().asFile.listFiles()!!.forEach { it.copyTo(inDir.resolve(it.name), overwrite = true) }
        cliProps.get().asFile.writeText("main-class=io.github.alenewport.silicon.cli.SiliconCli\nwin-console=true\n")
        val mainJar = inDir.list()!!.single { it.startsWith("silicon-app") }
        commandLine(buildList {
            addAll(listOf(jpackage.get(), "--type", type.get(), "--name", "Silicon", "--app-version", appVersion,
                "--vendor", "Silicon contributors", "--description", "Virtual computer architecture and digital logic lab",
                "--input", inDir.absolutePath, "--main-jar", mainJar, "--main-class", "io.github.alenewport.silicon.app.Launcher",
                "--java-options", "--enable-native-access=ALL-UNNAMED",
                "--add-launcher", "silicon-cli=" + cliProps.get().asFile.absolutePath,
                "--dest", dest.get().asFile.absolutePath))
            if (os.contains("mac")) addAll(listOf("--mac-package-identifier", "io.github.alenewport.silicon"))
            if (os.contains("win") && type.get() == "msi") addAll(listOf("--win-menu", "--win-shortcut", "--win-dir-chooser"))
        })
    }
}
