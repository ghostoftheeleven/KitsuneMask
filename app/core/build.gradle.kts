plugins {
    alias(libs.plugins.android.library)
    kotlin("plugin.parcelize")
    alias(libs.plugins.moshix)
    alias(libs.plugins.ksp)
    alias(libs.plugins.wire)
}

setupCoreLib()

ksp {
    arg("room.generateKotlin", "true")
}

wire {
    kotlin {}
}

android {
    namespace = "com.topjohnwu.magisk.core"

    lint {
        // Upstream ships incomplete locales. Kitsune's en/ru pairs are checked separately.
        warning += "MissingTranslation"
    }

    defaultConfig {
        // Use the very same lists as the Rust asset loader.
        for (kind in listOf("roots", "folders", "types")) {
            val names = rootFile("kitsune/asset-$kind.txt").readLines()
            require(names.isNotEmpty() && names.all { it.matches(Regex("[a-z0-9_]+")) })
            buildConfigField("String", "ASSET_${kind.uppercase()}", "\"${names.joinToString(",")}\"")
        }
        buildConfigField("String", "APP_PACKAGE_NAME", "\"${Config.applicationId}\"")
        buildConfigField("int", "APP_VERSION_CODE", "${Config.versionCode}")
        buildConfigField("int", "MANAGER_VERSION_CODE", "${Config.managerVersionCode}")
        buildConfigField("String", "APP_VERSION_NAME", "\"${Config.version}\"")
        consumerProguardFile("proguard-rules.pro")
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
    }
}

dependencies {
    coreLibraryDesugaring(libs.jdk.libs)

    api(libs.timber)
    api(libs.markwon.core)
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.wire.runtime)

    api(libs.libsu.core)
    api(libs.libsu.service)
    api(libs.libsu.nio)

    implementation(libs.retrofit)
    implementation(libs.retrofit.moshi)
    implementation(libs.retrofit.scalars)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.okhttp.dnsoverhttps)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.core.splashscreen)
    implementation(libs.core.ktx)
    implementation(libs.activity)
    implementation(libs.collection.ktx)
    implementation(libs.profileinstaller)

    // We also implement all our tests in this module.
    // However, we don't want to bundle test dependencies.
    // That's why we make it compileOnly.
    compileOnly(libs.test.junit)
    compileOnly(libs.test.uiautomator)
}
