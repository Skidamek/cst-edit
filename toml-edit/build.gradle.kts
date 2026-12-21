dependencies {
    api(project(":cst-edit"))
    testImplementation("com.google.code.gson:gson:2.11.0")
}

tasks.named<Jar>("jar") {
    manifest {
        attributes("Automatic-Module-Name" to "pl.skidam.tomledit")
    }
}

tasks.register<JavaExec>("fuzz") {
    jvmArgs("-Xmx1g")
    group = "verification"
    description = "Byte-level mutation and edit-sequence fuzz; -Pseed=N -Piters=N"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "pl.skidam.tomledit.FuzzMain"
    systemProperty("tomledit.seed", project.findProperty("seed") ?: "0")
    systemProperty("tomledit.iters", project.findProperty("iters") ?: "50000")
}

publishing {
    publications.named<MavenPublication>("mavenJava") {
        pom {
            description.set("Zero-dependency Java 17 lossless TOML 1.1.0 concrete syntax tree (CST) editor.")
        }
    }
}
