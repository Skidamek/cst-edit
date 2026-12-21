dependencies {
    api(project(":cst-edit"))
}

tasks.named<Jar>("jar") {
    manifest {
        attributes("Automatic-Module-Name" to "pl.skidam.iniedit")
    }
}

tasks.register<JavaExec>("fuzz") {
    jvmArgs("-Xmx1g")
    group = "verification"
    description = "Edit-sequence and byte-mutation fuzz; -Pseed=N -Piters=N"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "pl.skidam.iniedit.IniFuzzMain"
    systemProperty("iniedit.seed", project.findProperty("seed") ?: "0")
    systemProperty("iniedit.iters", project.findProperty("iters") ?: "50000")
}

publishing {
    publications.named<MavenPublication>("mavenJava") {
        pom {
            description.set("Zero-dependency Java 17 lossless INI, .properties, and key-value line file concrete syntax tree (CST) editor.")
        }
    }
}
