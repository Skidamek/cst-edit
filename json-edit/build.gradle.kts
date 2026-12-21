dependencies {
    api(project(":cst-edit"))
    testImplementation("com.google.code.gson:gson:2.11.0")
}

tasks.named<Jar>("jar") {
    manifest {
        attributes("Automatic-Module-Name" to "pl.skidam.jsonedit")
    }
}

tasks.register<JavaExec>("fuzz") {
    jvmArgs("-Xmx1g")
    group = "verification"
    description = "Byte-level mutation and edit-sequence fuzz; -Pseed=N -Piters=N"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "pl.skidam.jsonedit.JsonFuzzMain"
    systemProperty("jsonedit.seed", project.findProperty("seed") ?: "0")
    systemProperty("jsonedit.iters", project.findProperty("iters") ?: "50000")
}

publishing {
    publications.named<MavenPublication>("mavenJava") {
        pom {
            description.set("Zero-dependency Java 17 lossless JSON, JSONC, and JSON5 concrete syntax tree (CST) editor.")
        }
    }
}
