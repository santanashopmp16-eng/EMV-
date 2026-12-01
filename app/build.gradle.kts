plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "br.com.emvlog.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "br.com.emvlog.app"
        minSdk = 24
        targetSdk = 36   // Play Store: apps novos e atualizações precisam do Android 16 (API 36) desde 31/08/2026
        versionCode = (System.getenv("EMV_VERSAO_CODIGO") ?: "1").toInt()
        versionName = System.getenv("EMV_VERSAO_NOME") ?: "1.0"
        // Endereço do sistema aberto dentro do app (a ponte do leitor só responde a esta origem)
        buildConfigField("String", "SITE_URL", "\"https://emvlog.rf.gd/\"")
    }

    buildFeatures { buildConfig = true }

    // Chave de VALIDAÇÃO (teste interno). Mantém a mesma assinatura entre versões, para atualizar sem desinstalar.
    // Para publicar na Play Store, troque por uma chave privada guardada fora do repositório.
    signingConfigs {
        create("validacao") {
            storeFile = file("emv-validacao.keystore")
            storePassword = "emvvalidacao"
            keyAlias = "emv"
            keyPassword = "emvvalidacao"
        }
        // v191 · chave PARTICULAR (Play Store): vem dos "secrets" do GitHub, nunca fica no código
        val ks = System.getenv("EMV_KEYSTORE")
        if (!ks.isNullOrBlank() && file(ks).exists()) create("particular") {
            storeFile = file(ks)
            storePassword = System.getenv("EMV_KEYSTORE_SENHA")
            keyAlias = System.getenv("EMV_CHAVE_ALIAS") ?: "emv"
            keyPassword = System.getenv("EMV_CHAVE_SENHA") ?: System.getenv("EMV_KEYSTORE_SENHA")
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("validacao") }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("particular") ?: signingConfigs.getByName("validacao")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    val camerax = "1.4.1"
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")   // v225 · GPS "fundido" do Google: mais estável com a tela apagada
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    // ML Kit com o modelo DENTRO do app: funciona sem internet e sem esperar download do Google Play
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.0")
    testImplementation("junit:junit:4.13.2")
}
