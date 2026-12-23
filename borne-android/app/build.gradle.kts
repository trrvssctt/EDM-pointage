plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// Les modèles ONNX ne sont pas versionnés : on reprend ceux du serveur (../models, téléchargés par
// setup.sh) pour garantir que la borne calcule exactement les mêmes signatures que l'enrôlement.
val dossierModeles = rootProject.file("../models")
val modelesRequis = listOf("face_detection_yunet_2023mar.onnx", "face_recognition_sface_2021dec.onnx")
val assetsModeles = layout.buildDirectory.dir("generated/modeles")

val copierModeles by tasks.registering(Copy::class) {
    from(dossierModeles) { include(modelesRequis) }
    into(assetsModeles.map { it.dir("modeles") })
    doFirst {
        val manquants = modelesRequis.filterNot { dossierModeles.resolve(it).exists() }
        check(manquants.isEmpty()) { "Modèles manquants dans $dossierModeles : $manquants (lancez ./setup.sh)" }
    }
}

// Image de test et signature de référence calculée par le moteur Python (voir outils/generer_reference.py).
val assetsTest = layout.buildDirectory.dir("generated/assets-test")
val copierDonneesTest by tasks.registering(Copy::class) {
    from(rootProject.file("../tests/donnees")) { include("visage_test.jpg") }
    from(rootProject.file("outils")) { include("reference_*.json") }
    into(assetsTest)
}

android {
    namespace = "app.pointage.borne"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.pointage.borne"
        minSdk = 25 // Android 7.1.2 du Yecon TR08AC
        targetSdk = 35
        // Chaque APK publié pour la mise à jour à distance doit avoir un versionCode supérieur au précédent.
        versionCode = (findProperty("borne.versionCode") as String?)?.toInt() ?: 5
        versionName = (findProperty("borne.versionName") as String?) ?: "0.5.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Clé de signature des APK distribués : hors du dépôt (brief, section 8). Les mises à jour ne s'installent
    // que si elles sont signées par la même clé que la borne : la conserver et la sauvegarder précieusement.
    //   ~/.gradle/gradle.properties : borne.keystore=/chemin/borne.jks, borne.keystore.motDePasse=…, borne.cle=borne
    val keystore = (findProperty("borne.keystore") as String?)?.let(::file)
    signingConfigs {
        if (keystore != null) create("distribution") {
            storeFile = keystore
            storePassword = findProperty("borne.keystore.motDePasse") as String
            keyAlias = (findProperty("borne.cle") as String?) ?: "borne"
            keyPassword = (findProperty("borne.cle.motDePasse") as String?) ?: storePassword
        }
    }

    buildTypes {
        release {
            if (keystore != null) signingConfig = signingConfigs.getByName("distribution")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
        debug {
            // x86_64 en plus pour l'émulateur de développement.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        }
    }

    sourceSets {
        getByName("main").assets.srcDir(assetsModeles)
        getByName("androidTest").assets.srcDir(assetsTest)
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // Modèles non compressés dans l'APK : leur taille se lit sans les décompresser (openFd).
    androidResources { noCompress += "onnx" }
    packaging { jniLibs { useLegacyPackaging = true } }
}

tasks.named("preBuild") { dependsOn(copierModeles, copierDonneesTest) }

// Versions figées : les publications AndroidX à partir de mi-2025 exigent minSdk 23 ou plus.
// Toute dépendance qui demanderait plus que minSdk 25 fait échouer la fusion du manifeste.
dependencies {
    implementation("org.opencv:opencv:4.12.0")

    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // File d'attente hors ligne (étape 3).
    val room = "2.6.1"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // org.json réel pour les tests JVM (le SDK n'en fournit qu'un bouchon)
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.room:room-testing:2.6.1")
}
