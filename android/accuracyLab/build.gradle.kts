plugins {
    id("com.android.application")
}

// Compile the same targeting helpers without any service, network or account code.
val helpers = tasks.register<Sync>("copyTargetingHelpers") {
    from("../app/src/main/java/com/glidewish/app") {
        include("access/UiGeometry.kt", "access/LabelMatch.kt", "util/Coordinates.kt")
    }
    into(layout.buildDirectory.dir("generated/targeting"))
}

android {
    namespace = "com.glidewish.accuracylab"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.glidewish.accuracylab"
        minSdk = 26
        targetSdk = 37
    }
    sourceSets["main"].kotlin.srcDir("build/generated/targeting")
}

tasks.named("preBuild") { dependsOn(helpers) }
