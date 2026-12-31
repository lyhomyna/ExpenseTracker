buildscript {
 dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0") }
 repositories { google(); mavenCentral() }
}
plugins {
 id("com.android.application") version "9.5.3"
 id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
 id("com.google.devtools.ksp") version "2.3.16"
}
android {
 namespace="dev.local.expenses"
 compileSdk { version = release(37) { minorApiLevel = 2 } }
 defaultConfig {
  applicationId="dev.local.expenses"
  minSdk=26
  targetSdk=37
  versionCode=15
  versionName="0.15"
 }
 buildFeatures { compose=true }
 compileOptions { sourceCompatibility=JavaVersion.VERSION_17; targetCompatibility=JavaVersion.VERSION_17 }
 buildTypes {
  release { isDebuggable=false }
  debug { applicationIdSuffix=".debug" }
 }
}
dependencies {
 implementation(platform("androidx.compose:compose-bom:2026.12.00"))
 implementation("androidx.compose.material3:material3")
 implementation("androidx.compose.material:material-icons-extended:1.7.8")
 implementation("androidx.activity:activity-compose:1.13.1")
 implementation("com.journeyapps:zxing-android-embedded:4.3.0")
 implementation("com.google.zxing:core:3.5.3")
 implementation("androidx.room:room-runtime:2.8.5")
 implementation("androidx.sqlite:sqlite-framework:2.7.1")
 ksp("androidx.room:room-compiler:2.8.5")
 testImplementation("junit:junit:4.13.2")
}





