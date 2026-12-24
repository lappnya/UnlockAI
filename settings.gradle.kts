import java.util.Properties

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

val githubProps = Properties().apply {
    val propsFile = file("github.properties")
    if (propsFile.exists()) {
        propsFile.inputStream().use { load(it) }
    }
}

val gprUser: String = githubProps.getProperty("gpr.user")?.trim().takeUnless { it.isNullOrEmpty() }
    ?: System.getenv("GPR_USER")?.trim().takeUnless { it.isNullOrEmpty() }
    ?: System.getenv("GITHUB_ACTOR")?.trim().takeUnless { it.isNullOrEmpty() }
    ?: throw GradleException(
        "Missing GitHub Packages username. Copy github.properties.example to github.properties " +
            "or set GPR_USER / GITHUB_ACTOR."
    )
val gprKey: String = githubProps.getProperty("gpr.key")?.trim().takeUnless { it.isNullOrEmpty() }
    ?: System.getenv("GPR_KEY")?.trim().takeUnless { it.isNullOrEmpty() }
    ?: System.getenv("GITHUB_TOKEN")?.trim().takeUnless { it.isNullOrEmpty() }
    ?: throw GradleException(
        "Missing GitHub Packages token. Copy github.properties.example to github.properties " +
            "or set GPR_KEY / GITHUB_TOKEN (needs read:packages scope)."
    )

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://maven.pkg.github.com/tribalfs/oneui-design")
            credentials {
                username = gprUser
                password = gprKey
            }
        }
        maven {
            url = uri("https://maven.pkg.github.com/tribalfs/sesl-androidx")
            credentials {
                username = gprUser
                password = gprKey
            }
        }
        maven {
            url = uri("https://maven.pkg.github.com/tribalfs/sesl-material-components-android")
            credentials {
                username = gprUser
                password = gprKey
            }
        }
    }
}

rootProject.name = "UnlockAI"
include(":xposed-stub")
project(":xposed-stub").projectDir = file("gradle/xposed-stub")
