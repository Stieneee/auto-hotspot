plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.stieneee.autohotspot"
    compileSdk = 36
    defaultConfig {
        // App identity under the owner's domain (auto-hotspot.stiene.dev → reverse-domain).
        // The internal Kotlin namespace stays com.stieneee.autohotspot; only the installed
        // package id changes. The daemon class name is unaffected (separate module namespace).
        applicationId = "dev.stiene.autohotspot"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildTypes { release { isMinifyEnabled = false } }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.02"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    // Standalone Conscrypt: the ADB pairing handshake needs TLS keying-material export. Without a
    // bundled Conscrypt, libadb reflects on the PLATFORM com.android.org.conscrypt.Conscrypt, whose
    // exportKeyingMaterial(SSLSocket,String,byte[],int) signature is gone on Android 16
    // (NoSuchMethodException → pairing fails). Bundling org.conscrypt makes libadb's
    // SslUtils.isCustomConscrypt() true so it uses org.conscrypt.Conscrypt's stable signature.
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    // BouncyCastle: pin ALL three artifacts to the same version. A transitive dep bumps
    // bcprov to 1.81 while bcpkix/bcutil stay 1.78.1; that skew breaks class linking at
    // runtime (Failed resolution of org.bouncycastle.asn1.edec.EdECObjectIdentifiers during
    // ADB pairing keypair/cert generation). Keeping them aligned fixes it.
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81") // cert gen for pairing
    implementation("org.bouncycastle:bcprov-jdk15to18:1.81")
    implementation("org.bouncycastle:bcutil-jdk15to18:1.81")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}

// Ensure the privileged daemon dex is built into app assets before packaging.
tasks.named("preBuild") {
    dependsOn(":daemon:daemonDex")
}
