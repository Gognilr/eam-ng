plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ktlint)
}

android {
    namespace = "com.plant.eam.app.sync"
    compileSdk =
        libs.versions.compile.sdk
            .get()
            .toInt()
    defaultConfig {
        minSdk =
            libs.versions.min.sdk
                .get()
                .toInt()
    }
    packaging {
        resources {
            // Bouncy Castle 三个传递构件的 MIT 许可文件字节完全相同，测试 APK 保留其中一份；发布页完整展示该许可。
            pickFirsts += "/META-INF/LICENSE.md"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

ktlint { version.set("1.8.0") }

dependencies {
    implementation(project(":core:core-db"))
    implementation(project(":core:core-network"))
    implementation(project(":core:core-security"))
    implementation(libs.androidx.workmanager)
    implementation(libs.kotlinx.serialization.json)
}
