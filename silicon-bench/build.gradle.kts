dependencies {
    "implementation"(project(":silicon-core"))
    "implementation"("org.openjdk.jmh:jmh-core:1.37")
    "annotationProcessor"("org.openjdk.jmh:jmh-generator-annprocess:1.37")
}

// JMH via its own Main: no third-party Gradle plugin needed.
tasks.register<JavaExec>("jmh") {
    group = "benchmark"
    description = "Runs the JMH benchmarks. Pass -Pjmh.args='...' for JMH options."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = "org.openjdk.jmh.Main"
    args((findProperty("jmh.args") as String? ?: "-f 1 -wi 2 -i 3 -rf json -rff build/jmh-result.json").split(" "))
}
