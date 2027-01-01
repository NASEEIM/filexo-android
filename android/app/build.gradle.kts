plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// عنوان الموقع يُمرر عند البناء: -PsiteHost=example.org
val siteHost = (findProperty("siteHost") as String?)?.takeIf { Regex("[a-z0-9.-]+\\.[a-z]{2,}").matches(it) }
    ?: throw GradleException("siteHost is required")

android {
    namespace = "com.filexo.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.filexo.app"
        minSdk = 24
        targetSdk = 36
        versionCode = (findProperty("build") as String?)?.toInt() ?: 1
        versionName = "1.0.$versionCode"
        buildConfigField("String", "HOST", "\"$siteHost\"")
    }
    buildFeatures { buildConfig = true }
    androidResources { localeFilters += listOf("ar", "en") } // المكتبات تجلب 80 لغة لنصوص لا نعرضها
    signingConfigs {
        create("release") {
            // المفتاح من أسرار GitHub فقط، ولا يوجد في المستودع
            System.getenv("SIGN_FILE")?.let {
                storeFile = file(it)
                storePassword = System.getenv("SIGN_PASS")
                keyAlias = "filexo"
                keyPassword = System.getenv("SIGN_PASS")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (System.getenv("SIGN_FILE") != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core:1.16.0")
    implementation("androidx.webkit:webkit:1.12.1") // الدخول بالبصمة داخل التطبيق
    implementation("com.google.android.play:integrity:1.4.0") // مطفأ حتى ننزل في المتجر
    implementation("com.google.firebase:firebase-messaging:24.1.2")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
}
