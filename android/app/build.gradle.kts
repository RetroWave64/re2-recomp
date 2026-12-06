plugins {
    id("com.android.application")
}

// The native libraries (libSDL2.so, libleon.so, libclaire.so) are built by tools/build_android.sh
// into build/jniLibs: libleon.so and libclaire.so hold the lifted game, so they are never
// committed or shared. The same script puts the game's own icon (from the user's GOG install) in
// build/gameres; without it the APK has the drawn icon in res/.
val gameRes = rootProject.file("../build/gameres")
val gameIcon = gameRes.resolve("mipmap-anydpi-v26/ic_game.xml").isFile
// The SHA-256 of the LeonU.exe and ClaireU.exe the build was lifted from (tools/lift.py writes
// them): the setup screen only accepts those exes.
fun sha(game: String) = rootProject.file("../gen/$game/exe.sha256").let { if (it.isFile) it.readText().trim() else "" }

android {
    namespace = "com.re2thor.game"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.re2thor.game"
        resValue("string", "app_name", "RE2 (recomp)")
        minSdk = 30
        targetSdk = 36
        versionCode = 100                      // major * 10000 + minor * 100 + patch
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
        buildConfigField("String", "LEON_EXE_SHA256", "\"${sha("leon")}\"")
        buildConfigField("String", "CLAIRE_EXE_SHA256", "\"${sha("claire")}\"")
        manifestPlaceholders["appIcon"] = if (gameIcon) "@mipmap/ic_game" else "@mipmap/ic_launcher"
        manifestPlaceholders["appRoundIcon"] = if (gameIcon) "@mipmap/ic_game" else "@mipmap/ic_launcher_round"
    }

    lint { checkReleaseBuilds = false }

    sourceSets {
        getByName("main") {
            jniLibs.directories.add(rootProject.file("../build/jniLibs").path)
            if (gameIcon) res.directories.add(gameRes.path)
        }
    }

    buildFeatures { buildConfig = true; resValues = true }

    packaging { jniLibs { useLegacyPackaging = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
