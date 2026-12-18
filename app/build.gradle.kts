plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.baselineprofile)
    id("kotlin-parcelize")
}

android {
    namespace = "com.xjyzs.operator"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.xjyzs.operator"
        minSdk = 27
        targetSdk = 37
        versionCode = 12
        versionName = "3.0 Alpha 12"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        androidResources.localeFilters += listOf("zh", "en")

        signingConfigs {
            val hasSigningInfo =
                System.getenv("KEY_STORE_PASSWORD") != null && System.getenv("KEY_ALIAS") != null && System.getenv(
                    "KEY_PASSWORD"
                ) != null && file("${project.rootDir}/keystore.jks").exists()
            if (hasSigningInfo) {
                create("release") {
                    storeFile = file("${project.rootDir}/keystore.jks")
                    storePassword = System.getenv("KEY_STORE_PASSWORD") ?: ""
                    keyAlias = System.getenv("KEY_ALIAS") ?: ""
                    keyPassword = System.getenv("KEY_PASSWORD") ?: ""
                    enableV1Signing = false
                }
            }
        }

        flavorDimensions += "abi"
        productFlavors {
            val signingConfig = if (signingConfigs.findByName("release") != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            create("x86") {
                dimension = "abi"
                ndk { abiFilters.add("x86") }
                this.signingConfig = signingConfig
            }
            create("x86_64") {
                dimension = "abi"
                ndk { abiFilters.add("x86_64") }
                this.signingConfig = signingConfig
            }
            create("arm") {
                dimension = "abi"
                ndk { abiFilters.add("armeabi-v7a") }
                this.signingConfig = signingConfig
            }
            create("arm64Minsdk35") {
                dimension = "abi"
                ndk { abiFilters.add("arm64-v8a") }
                minSdk = 35
                isDefault=true
                this.signingConfig = signingConfig
            }
            create("arm64Minsdk29") {
                dimension = "abi"
                ndk { abiFilters.add("arm64-v8a") }
                minSdk = 29
                this.signingConfig = signingConfig
            }
            create("universal") {
                dimension = "abi"
                this.signingConfig = signingConfig
            }
        }

        buildTypes {
            release {
                isMinifyEnabled = true
                isShrinkResources = true
                proguardFiles(
                    file("proguard-android-optimize-custom.txt"), "proguard-rules.pro"
                )
                packaging {
                    resources {
                        excludes += setOf(
                            "DebugProbesKt.bin",
                            "kotlin-tooling-metadata.json",
                            "META-INF/**",
                            "kotlin/**"
                        )
                    }
                }
                tasks.configureEach {
                    doLast {
                        outputs.files.forEach { outputDir ->
                            val filesToDelete = setOf("PublicSuffixDatabase.list")
                            for (i in filesToDelete) {
                                val file = outputDir.resolve(i)
                                if (file.exists()) {
                                    file.delete()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures {
        compose = true
        aidl = true
    }
    lint {
        warning += "BlockedPrivateApi"
    }
}

baselineProfile {
    saveInSrc = true
    mergeIntoMain = true
    dexLayoutOptimization = true
    variants {
        create("arm64Minsdk35Release") {
            from(project(":baselineprofile"))
        }
    }
}

configurations.all {
    exclude(group = "androidx.navigationevent", module = "navigationevent-compose")
    exclude(group = "androidx.navigation", module = "navigationevent-compose")
}

dependencies {
    implementation(libs.androidx.compose.runtime.annotation)
    implementation(libs.androidx.profileinstaller)
    compileOnly(project(":hidden-api"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.savedstate.ktx)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.material3.adaptive.navigation.suite)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    implementation("com.google.code.gson:gson:2.14.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.0")
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)

    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("io.ktor:ktor-server-cio:3.6.1") {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
    }
    implementation("io.ktor:ktor-server-websockets:3.6.1") {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
    }
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore)

    implementation(libs.miuix.navigation)
    implementation(libs.androidx.navigationevent)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation("io.github.dokar3:quickjs-kt:1.1.3")
}