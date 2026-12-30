pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "raff-mesh"
include(":app", ":carry", ":radio", ":core:domain", ":core:mesh")
