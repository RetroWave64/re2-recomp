import java.util.Properties

plugins {
    id("com.android.application")
}

// The native libraries (libSDL2.so, libleon.so, libclaire.so) are built by tools/build_android.sh
// into build/jniLibs: libleon.so and libclaire.so hold the lifted game, so they are never
// committed or shared. The same script puts the game's own icon (from the user's GOG install) in
// build/gameres; without it the APK has the drawn icon in res/.
// -Pondevice=true (tools/build_ondevice.sh): the public APK, with no game code or art in it. It
// makes the game on the phone from the user's own exes (build/ondevice: the lifter, Python, clang
// and the runtime) and installs beside the other build (its own app id).
val onDevice = (findProperty("ondevice") as String?) == "true"
val gameRes = rootProject.file("../build/gameres")
val gameIcon = !onDevice && gameRes.resolve("mipmap-anydpi-v26/ic_game.xml").isFile
// The SHA-256 of the LeonU.exe and ClaireU.exe the build was lifted from (tools/lift.py writes
// them): the setup screen only accepts those exes.
fun sha(game: String) = rootProject.file("../gen/$game/exe.sha256").let { if (it.isFile) it.readText().trim() else "" }
// Release signing (the public APK, assembleRelease): a properties file with storeFile (relative
// to it), storePassword, keyAlias and keyPassword, named by -Psigning=<file> or RE2_SIGNING. It
// is kept outside the repo; every release must be signed with the same key, or an update would
// need an uninstall, which deletes the app's saves.
val signingFile = ((findProperty("signing") as String?) ?: System.getenv("RE2_SIGNING"))
    ?.let { file(it) }?.takeIf { it.isFile }
val signingProps = signingFile?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

android {
    namespace = "com.re2thor.game"
    compileSdk = 36

    defaultConfig {
        applicationId = if (onDevice) "com.re2thor.game.ondevice" else "com.re2thor.game"
        resValue("string", "app_name", if (onDevice) "RE2 (builds on device)" else "RE2 (recomp)")
        buildConfigField("boolean", "ON_DEVICE", onDevice.toString())
        minSdk = 30
        targetSdk = 36
        versionCode = 100                      // major * 10000 + minor * 100 + patch
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
        // A collection app (several games in one) builds this game with its own subfolder.
        buildConfigField("String", "GAME_SUBDIR", "\"\"")
        buildConfigField("String", "LEON_EXE_SHA256", "\"${sha("leon")}\"")
        buildConfigField("String", "CLAIRE_EXE_SHA256", "\"${sha("claire")}\"")
        manifestPlaceholders["appIcon"] = if (gameIcon) "@mipmap/ic_game" else "@mipmap/ic_launcher"
        manifestPlaceholders["appRoundIcon"] = if (gameIcon) "@mipmap/ic_game" else "@mipmap/ic_launcher_round"
    }

    signingConfigs {
        if (signingProps != null) create("release") {
            storeFile = signingFile!!.parentFile.resolve(signingProps.getProperty("storeFile"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        getByName("release") {
            if (signingProps != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    lint { checkReleaseBuilds = false }

    sourceSets {
        getByName("main") {
            if (onDevice) {
                jniLibs.directories.add(rootProject.file("../build/ondevice/jniLibs").path)
                assets.directories.add(rootProject.file("../build/ondevice/assets").path)
            } else {
                jniLibs.directories.add(rootProject.file("../build/jniLibs").path)
            }
            if (gameIcon) res.directories.add(gameRes.path)
        }
    }

    buildFeatures { buildConfig = true; resValues = true }

    packaging { jniLibs { useLegacyPackaging = true } }

    // toolchain.zip is deflated already: stored as is, so the app can read it straight from the APK
    androidResources { noCompress += listOf("zip") }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
