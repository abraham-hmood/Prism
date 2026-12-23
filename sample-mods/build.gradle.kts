plugins { id("com.android.application") }

android {
    namespace = "com.prism.samples"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.prism.samples"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
    flavorDimensions += "mod"
    productFlavors {
        create("gentle") { dimension = "mod"; applicationIdSuffix = ".gentle" }
        create("quiet") { dimension = "mod"; applicationIdSuffix = ".quiet" }
    }
}

for (flavor in listOf("gentle","quiet")) {
    val classes = tasks.register<JavaCompile>("compile"+flavor+"Jvm") {
        source("src/$flavor/java")
        classpath = files()
        options.release.set(17)
        destinationDirectory.set(layout.buildDirectory.dir("modClasses/$flavor"))
    }
    tasks.register<Jar>(flavor+"Jar") {
        archiveFileName.set("$flavor.jar")
        destinationDirectory.set(layout.buildDirectory.dir("mods"))
        from(classes) { include("**/*.class") }
        from("src/$flavor") { include("META-INF/prism-mod.xml") }
    }
}
