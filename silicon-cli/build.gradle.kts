plugins { application }

dependencies {
    implementation(project(":silicon-core"))
    implementation("info.picocli:picocli:4.7.7")
}

application {
    mainClass = "io.github.alenewport.silicon.cli.SiliconCli"
    applicationName = "silicon"
}
