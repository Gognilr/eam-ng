plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.ktlint)
}

android {
    namespace = "com.plant.eam.app.database"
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

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(project(":core:core-security"))
    api(libs.androidx.room.runtime)
    implementation(libs.androidx.sqlcipher)
    implementation(libs.kotlinx.serialization.json)
    ksp(libs.androidx.room.compiler)
}
