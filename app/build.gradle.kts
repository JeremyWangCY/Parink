plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "dev.gorp.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.gorp.app"
        minSdk = 26
        targetSdk = 35
        // versionCode = major * 10000 + minor * 100 + patch，只增不减。
        versionCode = 200
        versionName = "0.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // release 签名只从环境变量读（keystore 和密码都不进仓库）；四个变量缺任何一个就不签名，照样能打出 release 包验证 R8。
    val releaseKeystore = System.getenv("GORP_KEYSTORE_FILE")?.let { project.file(it) }?.takeIf { it.isFile }
    val releaseSecrets = listOf("GORP_KEYSTORE_PASSWORD", "GORP_KEY_ALIAS", "GORP_KEY_PASSWORD").map { System.getenv(it).orEmpty() }
    val canSign = releaseKeystore != null && releaseSecrets.all { it.isNotEmpty() }
    signingConfigs {
        // debug 用仓库里固定的 debug.keystore（只给 debug 用，密码是公开的 android）：
        // CI 每次打出来的 debug 包签名一致，能直接覆盖升级，不用先卸载丢数据。
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (canSign) create("release") {
            storeFile = releaseKeystore
            storePassword = releaseSecrets[0]
            keyAlias = releaseSecrets[1]
            keyPassword = releaseSecrets[2]
        }
    }

    buildTypes {
        // 本地有 keystore 时 debug 也用同一份签名：和 release 包互相覆盖安装不丢数据，
        // run-as 还能用。没配就用上面那份固定的 debug 签名，不影响别人。
        debug {
            if (canSign) signingConfig = signingConfigs.getByName("release")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (canSign) signingConfig = signingConfigs.getByName("release")
        }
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
}

// Room 每个版本的表结构存进 app/schemas 并入库：改了实体没升版本、或升了版本没写迁移，CI 都会失败（见 DbMigrationTest）。
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    // 页面路由：每个对话一个返回栈条目，ViewModel 跟着条目走，离开对话就清理。
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.javascriptengine:javascriptengine:1.1.1")
    implementation("androidx.concurrent:concurrent-futures-ktx:1.3.0")
    implementation("androidx.webkit:webkit:1.12.1")

    val room = "2.6.1"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // 记录表的 SQL 引擎在 App 里用 Android 自带的 SQLite；JVM 单测没有它，用 sqlite-jdbc 实现同一个 SqlDriver 接口。
    testImplementation("org.xerial:sqlite-jdbc:3.46.1.3")

    // 黑盒 UI 冒烟：用 UiAutomator 读无障碍节点，不依赖 Compose 的 idle 判定，也不需要 ui-test-manifest。
    // CI 每次推送都编译这些测试（assembleDebugAndroidTest），真机执行用 connectedDebugAndroidTest。
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
