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
    val verifyMemoryLeaks = register("verifyMemoryLeaks") {
        description = "Run static, reflection, and JVM GC memory-leak guard tests on extension classes"
        group = "verification"

        val extCompileTask = ":extensions:extension:compileReleaseJavaWithJavac"
        dependsOn(extCompileTask)

        val repoRoot = rootProject.projectDir
        val leakGuardDir = repoRoot.resolve("tools/leak-guard")
        val testSource = leakGuardDir.resolve("MemoryLeakGuardTest.java")
        val stubsDir = leakGuardDir.resolve("stubs")
        val extClassesDir = rootProject.projectDir.resolve(
            "extensions/extension/build/intermediates/javac/release/compileReleaseJavaWithJavac/classes"
        )
        val outDir = layout.buildDirectory.dir("leak-guard").get().asFile

        inputs.dir(leakGuardDir)
        inputs.dir(extClassesDir)
        outputs.dir(outDir)

        doLast {
            val sdkCandidates = mutableListOf<File>()
            System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { sdkCandidates.add(File(it)) }
            System.getenv("ANDROID_SDK_ROOT")?.takeIf { it.isNotBlank() }?.let { sdkCandidates.add(File(it)) }
            val localProps = repoRoot.resolve("local.properties")
            if (localProps.isFile) {
                localProps.readLines().firstOrNull { it.startsWith("sdk.dir=") }?.let { line ->
                    sdkCandidates.add(File(line.substringAfter("sdk.dir=").trim()))
                }
            }
            sdkCandidates.add(File("/opt/android-sdk"))

            var androidJar: File? = null
            for (sdk in sdkCandidates) {
                val platforms = File(sdk, "platforms")
                if (platforms.isDirectory) {
                    val found = platforms.listFiles()
                        ?.filter { it.isDirectory && File(it, "android.jar").isFile }
                        ?.sortedByDescending { it.name }
                        ?.firstOrNull()
                    if (found != null) {
                        androidJar = File(found, "android.jar")
                        break
                    }
                }
            }
            if (androidJar == null || !androidJar.isFile) {
                throw GradleException("verifyMemoryLeaks: could not locate android.jar (checked ANDROID_HOME, ANDROID_SDK_ROOT, local.properties, /opt/android-sdk)")
            }

            if (!extClassesDir.isDirectory) {
                throw GradleException("verifyMemoryLeaks: compiled extension classes not found at $extClassesDir")
            }

            outDir.mkdirs()
            val javaHome = System.getProperty("java.home")
            val javac = File(javaHome, "bin/javac").absolutePath
            val javaBin = File(javaHome, "bin/java").absolutePath
            val cp = listOf(extClassesDir.absolutePath, androidJar.absolutePath).joinToString(File.pathSeparator)

            val sources = mutableListOf(testSource.absolutePath)
            if (stubsDir.isDirectory) {
                stubsDir.walkTopDown().filter { it.isFile && it.extension == "java" }.forEach {
                    sources.add(it.absolutePath)
                }
            }
            val compileCmd = mutableListOf(javac, "-cp", cp, "-d", outDir.absolutePath)
            compileCmd.addAll(sources)
            val compileProc = ProcessBuilder(compileCmd)
                .redirectErrorStream(true)
                .start()
            val compileOut = compileProc.inputStream.bufferedReader().readText()
            val compileExit = compileProc.waitFor()
            if (compileExit != 0) {
                throw GradleException("verifyMemoryLeaks: failed to compile MemoryLeakGuardTest:\n$compileOut")
            }

            val runCp = listOf(outDir.absolutePath, extClassesDir.absolutePath, androidJar.absolutePath)
                .joinToString(File.pathSeparator)
            val runProc = ProcessBuilder(javaBin, "-cp", runCp, "MemoryLeakGuardTest", extClassesDir.absolutePath, repoRoot.absolutePath)
                .redirectErrorStream(true)
                .start()
            val runOut = runProc.inputStream.bufferedReader().readText()
            val runExit = runProc.waitFor()
            logger.lifecycle(runOut.trimEnd())
            if (runExit != 0) {
                throw GradleException("verifyMemoryLeaks failed (exit $runExit)")
            }
        }
    }

    val verifySmoothness = register("verifySmoothness") {
        description = "Run 120 Hz smoothness regression guards, bytecode UI hot-path audit, and frame-budget benchmarks"
        group = "verification"

        val extCompileTask = ":extensions:extension:compileReleaseJavaWithJavac"
        dependsOn(extCompileTask)

        val repoRoot = rootProject.projectDir
        val smoothGuardDir = repoRoot.resolve("tools/smoothness-guard")
        val leakStubsDir = repoRoot.resolve("tools/leak-guard/stubs")
        val testSource = smoothGuardDir.resolve("SmoothnessGuardTest.java")
        val extClassesDir = rootProject.projectDir.resolve(
            "extensions/extension/build/intermediates/javac/release/compileReleaseJavaWithJavac/classes"
        )
        val outDir = layout.buildDirectory.dir("smoothness-guard").get().asFile

        inputs.dir(smoothGuardDir)
        inputs.dir(extClassesDir)
        outputs.dir(outDir)

        doLast {
            val sdkCandidates = mutableListOf<File>()
            System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { sdkCandidates.add(File(it)) }
            System.getenv("ANDROID_SDK_ROOT")?.takeIf { it.isNotBlank() }?.let { sdkCandidates.add(File(it)) }
            val localProps = repoRoot.resolve("local.properties")
            if (localProps.isFile) {
                localProps.readLines().firstOrNull { it.startsWith("sdk.dir=") }?.let { line ->
                    sdkCandidates.add(File(line.substringAfter("sdk.dir=").trim()))
                }
            }
            sdkCandidates.add(File("/opt/android-sdk"))

            var androidJar: File? = null
            for (sdk in sdkCandidates) {
                val platforms = File(sdk, "platforms")
                if (platforms.isDirectory) {
                    val found = platforms.listFiles()
                        ?.filter { it.isDirectory && File(it, "android.jar").isFile }
                        ?.sortedByDescending { it.name }
                        ?.firstOrNull()
                    if (found != null) {
                        androidJar = File(found, "android.jar")
                        break
                    }
                }
            }
            if (androidJar == null || !androidJar.isFile) {
                throw GradleException("verifySmoothness: could not locate android.jar (checked ANDROID_HOME, ANDROID_SDK_ROOT, local.properties, /opt/android-sdk)")
            }

            if (!extClassesDir.isDirectory) {
                throw GradleException("verifySmoothness: compiled extension classes not found at $extClassesDir")
            }

            outDir.mkdirs()
            val javaHome = System.getProperty("java.home")
            val javac = File(javaHome, "bin/javac").absolutePath
            val javaBin = File(javaHome, "bin/java").absolutePath
            val cp = listOf(extClassesDir.absolutePath, androidJar.absolutePath).joinToString(File.pathSeparator)

            val sources = mutableListOf(testSource.absolutePath)
            if (leakStubsDir.isDirectory) {
                leakStubsDir.walkTopDown().filter { it.isFile && it.extension == "java" }.forEach {
                    sources.add(it.absolutePath)
                }
            }
            val compileCmd = mutableListOf(javac, "-cp", cp, "-d", outDir.absolutePath)
            compileCmd.addAll(sources)
            val compileProc = ProcessBuilder(compileCmd)
                .redirectErrorStream(true)
                .start()
            val compileOut = compileProc.inputStream.bufferedReader().readText()
            val compileExit = compileProc.waitFor()
            if (compileExit != 0) {
                throw GradleException("verifySmoothness: failed to compile SmoothnessGuardTest:\n$compileOut")
            }

            val runCp = listOf(outDir.absolutePath, extClassesDir.absolutePath, androidJar.absolutePath)
                .joinToString(File.pathSeparator)
            val runProc = ProcessBuilder(javaBin, "-cp", runCp, "SmoothnessGuardTest", extClassesDir.absolutePath, repoRoot.absolutePath)
                .redirectErrorStream(true)
                .start()
            val runOut = runProc.inputStream.bufferedReader().readText()
            val runExit = runProc.waitFor()
            logger.lifecycle(runOut.trimEnd())
            if (runExit != 0) {
                throw GradleException("verifySmoothness failed (exit $runExit)")
            }
        }
    }

    named("check") {
        dependsOn(verifyMemoryLeaks, verifySmoothness)
    }

    register<JavaExec>("generatePatchesList") {
        description = "Build patch with patch list"

        dependsOn(build, verifyMemoryLeaks, verifySmoothness)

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
