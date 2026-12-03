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
