import java.util.Properties

plugins {
    id("java-library")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

sourceSets {
    main {
        java.srcDirs("../../stub_src")
    }
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) {
        f.inputStream().use { load(it) }
    }
}
val sdkDir = localProps.getProperty("sdk.dir") ?: "D:/Programs/AndroidSDK"
val androidJar = file("$sdkDir/platforms/android-36/android.jar")

dependencies {
    compileOnly(files(androidJar))
}
