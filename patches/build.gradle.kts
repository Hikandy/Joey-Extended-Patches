group = "app.mightymorphing"

patches {
    about {
        name = "Joey Extended Patches"
        description = "Extended patches for Joey for Reddit 2.1.6.5 (compatible with Morphe). Forked from Mighty Morphing by ZoomSass."
        source = "https://github.com/Hikandy/Joey-Extended-Patches"
        author = "Hikandy"
        contact = "https://github.com/Hikandy/Joey-Extended-Patches/issues"
        website = "https://github.com/Hikandy/Joey-Extended-Patches"
        license = "GPLv3"
    }
}

// Separate configuration so gson is available at runtime for the
// generatePatchesList task but never bundled into the APK.
val patchListGeneratorClasspath = configurations.create("patchListGeneratorClasspath")

dependencies {
    compileOnly(libs.gson)
    patchListGeneratorClasspath(libs.gson)
}

tasks {
    register<JavaExec>("generatePatchesList") {
        description = "Build patch with patch list"

        dependsOn(build)

        classpath = sourceSets["main"].runtimeClasspath + patchListGeneratorClasspath
        mainClass.set("util.PatchListGeneratorKt")
    }

    // ProblemReport shows the bundle version. bundle-version.txt gets the version this build uses.
    processResources {
        val bundleVersion = project.version.toString()
        inputs.property("bundleVersion", bundleVersion)
        filesMatching("bundle-version.txt") {
            expand("bundleVersion" to bundleVersion)
        }
    }

    // Used by gradle-semantic-release-plugin.
    publish {
        dependsOn("generatePatchesList")
    }
}
