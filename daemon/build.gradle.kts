plugins {
    id("com.android.library")
}

android {
    namespace = "com.stieneee.autohotspot.daemon"
    compileSdk = 36
    defaultConfig {
        minSdk = 30
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Package the compiled daemon classes into a single dex and copy it into the
// app assets so a later task can push + launch it under the shell UID.
val daemonDex by tasks.registering(Exec::class) {
    dependsOn("compileReleaseJavaWithJavac")

    val buildTools = "${android.sdkDirectory}/build-tools/35.0.0"
    val classes = layout.buildDirectory.dir("intermediates/javac/release/compileReleaseJavaWithJavac/classes")
    val assetsDir = rootProject.file("app/src/main/assets")
    val classesDex = File(assetsDir, "classes.dex")
    val daemonDexFile = File(assetsDir, "hotspot-daemon.dex")

    inputs.dir(classes)
    outputs.file(daemonDexFile)

    doFirst {
        assetsDir.mkdirs()
        // d8 does not accept a directory; enumerate the compiled .class files.
        val classFiles = classes.get().asFile.walkTopDown()
            .filter { it.isFile && it.extension == "class" }
            .map { it.absolutePath }
            .toList()
        if (classFiles.isEmpty()) {
            throw GradleException("No compiled daemon classes found in ${classes.get().asFile}")
        }
        commandLine(
            listOf("$buildTools/d8", "--min-api", "30", "--output", assetsDir.absolutePath) + classFiles
        )
    }

    // d8 emits classes.dex; rename it to hotspot-daemon.dex.
    doLast {
        daemonDexFile.delete()
        if (!classesDex.renameTo(daemonDexFile)) {
            throw GradleException("Failed to rename ${classesDex} -> ${daemonDexFile}")
        }
    }
}
