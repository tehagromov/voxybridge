import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    id("com.gtnewhorizons.gtnhconvention")
}

extra["modVersion"] = "0.1.0-dev"

dependencies {
    implementation("it.unimi.dsi:fastutil:8.5.18")
    shadowCompile("org.joml:joml:1.10.5") {
        isTransitive = false
    }
}

//1.7.10 FML's mod-discovery scanner chokes on META-INF/versions/* (multi-release)
//entries and refuses to load the whole jar, so strip them from every produced jar.
val stripMultiRelease: (org.gradle.api.Task) -> Unit = { _: org.gradle.api.Task ->
    val dir = layout.buildDirectory.dir("libs").get().asFile
    dir.listFiles()?.filter { it.name.endsWith(".jar") }?.forEach { file ->
        val tmp = File(file.parentFile, file.name + ".tmp")
        ZipFile(file).use { zin ->
            ZipOutputStream(tmp.outputStream().buffered()).use { zout ->
                val entries = zin.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || entry.name.startsWith("META-INF/versions/")) continue
                    zout.putNextEntry(ZipEntry(entry.name))
                    zout.write(zin.getInputStream(entry).readBytes())
                    zout.closeEntry()
                }
            }
        }
        if (file.delete()) {
            tmp.renameTo(file)
        }
    }
}
tasks.withType<org.gradle.jvm.tasks.Jar>().configureEach { doLast(stripMultiRelease) }
tasks.withType<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>().configureEach { doLast(stripMultiRelease) }

minecraft {
    extraRunJvmArguments.add("-Dangelica.debug.testBlocks=true")
    extraRunJvmArguments.add("-Dsun.net.client.defaultConnectTimeout=5000")
    extraRunJvmArguments.add("-Dsun.net.client.defaultReadTimeout=5000")
}