import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.javadoc.Javadoc
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.external.javadoc.StandardJavadocDocletOptions
import org.gradle.jvm.tasks.Jar

val mavenGroup = providers.gradleProperty("maven_group").get()
val libVersion = providers.gradleProperty("lib_version").get()

subprojects {
    apply(plugin = "java-library")
    apply(plugin = "maven-publish")

    group = mavenGroup
    version = libVersion

    repositories {
        mavenCentral()
    }

    configure<JavaPluginExtension> {
        withSourcesJar()
        withJavadocJar()
    }

    tasks.withType<JavaCompile>().configureEach {
        options.release.set(17)
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
    }

    tasks.named<JavaCompile>("compileJava") {
        options.debugOptions.debugLevel = "lines,source"
    }

    tasks.withType<Javadoc>().configureEach {
        isFailOnError = true
        (options as StandardJavadocDocletOptions).apply {
            encoding = "UTF-8"
            charSet = "UTF-8"
            addStringOption("Xdoclint:all", "-quiet")
            addBooleanOption("Werror", true)
        }
    }

    tasks.named<Jar>("jar") {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
        from(rootProject.file("LICENSE")) {
            into("META-INF")
        }
        manifest {
            attributes(
                "Implementation-Title" to project.name,
                "Implementation-Version" to project.version
            )
        }
    }

    dependencies {
        "testImplementation"(platform("org.junit:junit-bom:5.10.2"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        testLogging {
            events("failed")
            exceptionFormat = TestExceptionFormat.FULL
        }
    }

    configure<PublishingExtension> {
        publications {
            create<MavenPublication>("mavenJava") {
                from(components["java"])
                pom {
                    name.set(project.name)
                    url.set("https://github.com/Skidamek/cst-edit")
                    licenses {
                        license {
                            name.set("BSD 3-Clause License")
                            url.set("https://opensource.org/licenses/BSD-3-Clause")
                        }
                    }
                    developers {
                        developer {
                            id.set("Skidamek")
                            name.set("skidam")
                        }
                    }
                    scm {
                        connection.set("scm:git:https://github.com/Skidamek/cst-edit.git")
                        developerConnection.set("scm:git:ssh://git@github.com:Skidamek/cst-edit.git")
                        url.set("https://github.com/Skidamek/cst-edit")
                    }
                }
            }
        }
        repositories {
            maven {
                name = "mavenRepo"
                url = providers
                    .gradleProperty("mavenRepoDir")
                    .map { rootProject.file(it).toURI() }
                    .orElse(
                        rootProject.layout.buildDirectory
                            .dir("maven-repo")
                            .map { it.asFile.toURI() },
                    )
                    .get()
            }
        }
    }
}
