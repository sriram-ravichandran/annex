pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
rootProject.name = "Annex"
include(":core", ":app")
if (providers.gradleProperty("enableSamsungSdk").orNull == "true") include(":samsung")
