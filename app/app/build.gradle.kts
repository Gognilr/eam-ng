import org.gradle.api.DefaultTask
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.kotlin.serialization)
}

val configuredApiOrigin = providers.gradleProperty("eamApiOrigin").orElse("").get()
val escapedApiOrigin = configuredApiOrigin.replace("\\", "\\\\").replace("\"", "\\\"")
if (configuredApiOrigin.isNotBlank()) {
    val origin = URI(configuredApiOrigin)
    require(origin.scheme.equals("https", ignoreCase = true) && !origin.host.isNullOrBlank()) {
        "eamApiOrigin 必须是 HTTPS 部署 origin"
    }
    require(origin.rawUserInfo == null && origin.rawQuery == null && origin.rawFragment == null) {
        "eamApiOrigin 不得包含凭据、查询或片段"
    }
    require(origin.rawPath.isNullOrEmpty() || origin.rawPath == "/") { "eamApiOrigin 必须是 origin，不能包含路径" }
}

abstract class PrepareDeploymentTrustAsset : DefaultTask() {
    @get:InputFile
    @get:Optional
    abstract val sourceFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val output = outputDirectory.get().asFile
        check(output.mkdirs() || output.isDirectory) { "无法创建部署根证书构建目录" }
        val destination = File(output, "eam-private-root-ca.pem")
        if (destination.exists()) check(destination.delete()) { "无法清理旧的部署根证书构建产物" }
        sourceFile.orNull?.asFile?.copyTo(destination, overwrite = true)
    }
}

val configuredRootPath = providers.gradleProperty("eamPrivateRootPemPath").orNull
val configuredRootFile = configuredRootPath?.let { file(it).canonicalFile }
if (configuredRootFile != null) {
    require(configuredRootFile.isFile) { "eamPrivateRootPemPath 指向的部署根证书不存在" }
    require(!configuredRootFile.toPath().startsWith(projectDir.canonicalFile.toPath())) {
        "企业私有根证书必须由工作树外的部署配置提供"
    }
}
val prepareDeploymentTrustAsset =
    tasks.register<PrepareDeploymentTrustAsset>("prepareDeploymentTrustAsset") {
        outputDirectory.set(layout.buildDirectory.dir("generated/deploymentAssets/main"))
        if (configuredRootFile != null) sourceFile.set(configuredRootFile)
    }

android {
    namespace = "com.plant.eam.app"
    compileSdk =
        libs.versions.compile.sdk
            .get()
            .toInt()

    defaultConfig {
        applicationId = "com.plant.eam.app"
        minSdk =
            libs.versions.min.sdk
                .get()
                .toInt()
        targetSdk =
            libs.versions.target.sdk
                .get()
                .toInt()
        versionCode = 1
        versionName = providers.gradleProperty("eamAppVersion").orElse("0.0.0").get()
        buildConfigField("String", "EAM_API_ORIGIN", "\"$escapedApiOrigin\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.all { it.useJUnitPlatform() }
    }

    packaging {
        resources {
            // 完整第三方许可与 NOTICE 随用户可访问的本地许可资产展示；排除冲突的重复 JAR 副本。
            excludes += "/META-INF/LICENSE.md"
            excludes += "/META-INF/LICENSE.txt"
            excludes += "/META-INF/LICENSE-notice.md"
        }
    }
}

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(
        prepareDeploymentTrustAsset,
        PrepareDeploymentTrustAsset::outputDirectory,
    )
}

val verifyReleaseRuntimeLicenseInventory =
    tasks.register("verifyReleaseRuntimeLicenseInventory") {
        group = "verification"
        description = "校验开源许可资产覆盖且仅覆盖 release 运行时外部依赖。"
        val licenseAsset = layout.projectDirectory.file("src/main/assets/open-source-licenses.txt")
        inputs.file(licenseAsset)

        doLast {
            val assetFile = licenseAsset.asFile
            check(assetFile.isFile) { "缺少 App 发布运行时开源许可资产：${assetFile.path}" }
            val licenseText = assetFile.readText(Charsets.UTF_8)
            val coordinatePattern = Regex("(?m)^([A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+)$")
            val listedMatches = coordinatePattern.findAll(licenseText).map { it.groupValues[1] }.toList()
            val listedCoordinates = listedMatches.toSet()
            check(listedCoordinates.size == listedMatches.size) {
                "开源许可资产存在重复运行时依赖坐标。"
            }

            val runtimeArtifacts =
                configurations
                    .getByName("releaseRuntimeClasspath")
                    .incoming
                    .artifactView { componentFilter { it is ModuleComponentIdentifier } }
                    .artifacts
                    .artifacts
            val resolvedCoordinates =
                runtimeArtifacts
                    .mapNotNull { artifact ->
                        (artifact.id.componentIdentifier as? ModuleComponentIdentifier)?.let {
                            "${it.group}:${it.module}:${it.version}"
                        }
                    }.toSet()

            val missing = resolvedCoordinates - listedCoordinates
            val stale = listedCoordinates - resolvedCoordinates
            check(missing.isEmpty() && stale.isEmpty()) {
                "开源许可资产与 releaseRuntimeClasspath 不一致；缺少=$missing，多余=$stale"
            }
            check(licenseText.contains("Copyright (c) 2008-2026, ZETETIC, LLC")) {
                "开源许可资产缺少 SQLCipher Community Edition 版权归属。"
            }
            check(licenseText.contains("SOFTWARE IS PROVIDED BY ZETETIC LLC")) {
                "开源许可资产缺少 SQLCipher Community Edition 完整免责声明。"
            }
            check(licenseText.contains("Copyright 2011 The LibYuv Project Authors")) {
                "开源许可资产缺少 camera-core 中 libyuv 的 BSD 许可归属。"
            }
            check(licenseText.contains("Jakarta Dependency Injection is a trademark of the Eclipse Foundation")) {
                "开源许可资产缺少 Jakarta Injection NOTICE 归属。"
            }
            check(licenseText.contains("END OF TERMS AND CONDITIONS")) {
                "开源许可资产缺少 Apache License 2.0 完整文本。"
            }
            println("RELEASE_RUNTIME_LICENSE_COMPONENTS=${resolvedCoordinates.size}")
            println("RELEASE_RUNTIME_LICENSE_INVENTORY=PASS")
        }
    }

tasks.named("check") {
    dependsOn(verifyReleaseRuntimeLicenseInventory)
}

ktlint {
    version.set("1.8.0")
    filter {
        exclude { element -> element.file.toPath().any { it.toString() == "generated" } }
    }
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        require(providers.gradleProperty("eamAppVersion").isPresent) {
            "发布构建必须由受控构建参数提供 eamAppVersion；不得使用开发默认版本。"
        }
        require(configuredApiOrigin.isNotBlank()) { "发布构建必须由受控构建参数提供 eamApiOrigin" }
        val rootPath = providers.gradleProperty("eamPrivateRootPemPath").orNull
        require(rootPath != null && file(rootPath).isFile) { "发布构建必须提供企业私有根证书部署文件" }
    }
}

dependencies {
    implementation(project(":core:core-network"))
    implementation(project(":core:core-db"))
    implementation(project(":core:core-sync"))
    implementation(project(":core:core-security"))
    implementation(project(":core:core-device"))
    implementation(project(":core:core-ui"))
    implementation(project(":feature:feature-login"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.workmanager)
    implementation(libs.hilt.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.retrofit)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.bouncycastle.bcprov)
    testImplementation(libs.bouncycastle.bcpkix)
    testImplementation(libs.bouncycastle.bcutil)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.junit.jupiter.api)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
