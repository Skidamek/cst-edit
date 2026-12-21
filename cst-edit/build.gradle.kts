tasks.named<Jar>("jar") {
    manifest {
        attributes("Automatic-Module-Name" to "pl.skidam.cstedit")
    }
}

publishing {
    publications.named<MavenPublication>("mavenJava") {
        pom {
            description.set("Shared code of toml-edit, json-edit, and ini-edit.")
        }
    }
}
