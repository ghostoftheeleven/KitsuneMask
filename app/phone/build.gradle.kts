plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

// Keep this APK independent of the manager, its native payload and its manifest.
android {
    namespace = "com.topjohnwu.magisk.core"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "dev.kitsunemask.phone"
        minSdk = 24
        targetSdk = 37
        versionCode = 3110002
        versionName = "31.1-kitsune.phone.2"

        for (kind in listOf("roots", "folders", "types")) {
            val names = rootFile("kitsune/asset-$kind.txt").readLines()
            require(names.isNotEmpty() && names.all { it.matches(Regex("[a-z0-9_]+")) })
            buildConfigField("String", "ASSET_${kind.uppercase()}", "\"${names.joinToString(",")}\"")
        }
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    val signing = Config["keyStore"]?.let { path ->
        signingConfigs.create("phoneRelease") {
            storeFile = rootFile(path)
            storePassword = Config["keyStorePass"]
            keyAlias = Config["keyAlias"]
            keyPassword = Config["keyPass"]
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildTypes {
        release {
            signingConfig = signing
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
}

// Only these two reader files, their strings and the fox artwork are shared.
abstract class PhoneInputs : Sync() {
    @get:OutputDirectory
    abstract val outputFolder: DirectoryProperty
}

val zipReader = tasks.register<PhoneInputs>("syncZipReader") {
    outputFolder.set(layout.buildDirectory.dir("generated/reader/kotlin"))
    into(outputFolder)
    from(rootProject.file("apk/src/main/java/com/topjohnwu/magisk/ui/home")) {
        include("KitsuneModuleCheck.kt", "ModuleZipCheck.kt")
    }
}
val phoneResources = tasks.register<PhoneInputs>("syncPhoneResources") {
    outputFolder.set(layout.buildDirectory.dir("generated/reader/res"))
    into(outputFolder)
    from(rootProject.file("core/src/main/res")) {
        include("values/kitsune_check.xml", "values-ru/kitsune_check.xml")
        include("drawable/ic_logo.xml", "drawable/ic_magisk.xml", "drawable/ic_magisk_padded.xml")
        include("drawable-v26/ic_launcher.xml")
    }
}
androidComponents {
    onVariants { variant ->
        variant.sources.kotlin?.addGeneratedSourceDirectory(zipReader, PhoneInputs::outputFolder)
        variant.sources.res?.addGeneratedSourceDirectory(phoneResources, PhoneInputs::outputFolder)
    }
}

dependencies {
    implementation(project(":bridge"))
    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
}
