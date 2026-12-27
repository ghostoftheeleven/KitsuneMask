plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
}

setupCommon()

android {
    namespace = "dev.kitsunemask.bridge"
    buildFeatures { compose = true }
    defaultConfig { consumerProguardFiles("consumer-rules.pro") }
}

dependencies {
    debugImplementation(libs.shizuku.aidl)
    debugImplementation(libs.shizuku.shared)
    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.libadb.android)
    implementation(libs.conscrypt.android)
    implementation(libs.certificate.builder)
    testImplementation(libs.junit4)
}
