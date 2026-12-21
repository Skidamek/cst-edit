tasks.named<Jar>("jar") {
    manifest {
        attributes("Automatic-Module-Name" to "pl.skidam.cstedit")
    }
}

publishing {
    publications.named<MavenPublication>("mavenJava") {
        pom {
            description.set("Zero-dependency Java 17 shared core for lossless concrete syntax tree (CST) document editors.")
        }
    }
}
