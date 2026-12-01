pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
        if (providers.gradleProperty("useCnMirrors").orNull == "true") {
            maven { url = uri("https://maven.aliyun.com/repository/google") }
            maven { url = uri("https://maven.aliyun.com/repository/public") }
            maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        if (providers.gradleProperty("useCnMirrors").orNull == "true") {
            maven { url = uri("https://maven.aliyun.com/repository/google") }
            maven { url = uri("https://maven.aliyun.com/repository/public") }
        }
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "litube"
include(":app")

// Explicit opt-in for developing the standalone core alongside the app.
providers.gradleProperty("mscProjectDir").orNull?.let { source ->
    includeBuild(source) {
        dependencySubstitution {
            substitute(module("com.github.HydeYYHH:MediaServiceCore")).using(project(":common"))
        }
    }
}
