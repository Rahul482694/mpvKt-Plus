import com.android.build.api.variant.FilterConfiguration
import dev.detekt.gradle.Detekt
import org.apache.commons.io.output.ByteArrayOutputStream
import org.gradle.kotlin.dsl.aboutLibraries
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
  alias(libs.plugins.ksp)
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose.compiler)
  alias(libs.plugins.room)
  alias(libs.plugins.detekt)
  alias(libs.plugins.about.libraries)
  alias(libs.plugins.kotlinx.serialization)
  alias(libs.plugins.metro)
}

// The release keystore comes from CI secrets (see .github/workflows/build.yml). Without it the
// release build stays unsigned, so a plain local build still works.
val keystorePath: String? = System.getenv("MPVKT_KEYSTORE")

android {
  namespace = "live.mehiz.mpvkt"
  compileSdk = 37

  defaultConfig {
    // Its own id under Rahul's name, so this build installs beside an F-Droid or Play mpvKt
    // instead of replacing it. The Kotlin namespace stays upstream's.
    applicationId = "io.github.rahul482694.mpvkt"
    minSdk = 24
    targetSdk = 36
    versionCode = 23
    versionName = "1.1.21"

    vectorDrawables {
      useSupportLibrary = true
    }

    buildConfigField("String", "GIT_SHA", "\"${getCommitSha()}\"")
    buildConfigField("int", "GIT_COUNT", getCommitCount())
  }
  splits {
    abi {
      isEnable = true
      reset()
      // Phones only: these two cover the fork's builds.
      include("armeabi-v7a", "arm64-v8a")
      isUniversalApk = false
    }
  }

  signingConfigs {
    if (keystorePath != null) {
      create("release") {
        storeFile = file(keystorePath)
        storePassword = System.getenv("MPVKT_STORE_PASSWORD")
        keyAlias = System.getenv("MPVKT_KEY_ALIAS")
        keyPassword = System.getenv("MPVKT_KEY_PASSWORD")
      }
    }
  }

  buildTypes {
    named("release") {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro",
      )
      if (keystorePath != null) {
        signingConfig = signingConfigs.getByName("release")
      }
    }
    create("preview") {
      initWith(getByName("release"))

      signingConfig = signingConfigs["debug"]
      applicationIdSuffix = ".preview"
      versionNameSuffix = "-${getCommitCount()}"
    }
    named("debug") {
      applicationIdSuffix = ".debug"
      versionNameSuffix = "-${getCommitCount()}"
    }
  }
  compileOptions {
    // NewPipe Extractor needs newer Java library calls than older Android has
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    viewBinding = false
    buildConfig = true
  }
  composeCompiler {
    includeSourceInformation = true
  }
  packaging {
    jniLibs {
      // yt-dlp's bundled Python must be extracted to run.
      useLegacyPackaging = true
    }
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
      excludes += "/META-INF/*.kotlin_module"
      excludes += "/META-INF/versions/**"
      excludes += "/google/protobuf/*.proto"
      excludes += "/DebugProbesKt.bin"
    }
  }
  val abiCodes = mapOf(
    "armeabi-v7a" to 1,
    "arm64-v8a" to 2,
    "x86" to 3,
    "x86_64" to 4,
  )
  androidComponents {
    onVariants { variant ->
      variant.outputs.forEach { output ->
        val abi = output.filters.find { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
        output.versionCode.set((output.versionCode.orNull ?: 0) * 10 + (abiCodes[abi] ?: 0))
      }
    }
  }
  androidResources {
    generateLocaleConfig = true
    // Strip ~80 unused AppCompat/Material translations while keeping all 7 app languages.
    localeFilters += listOf("en", "es", "id", "ja-rJP", "pt-rBR", "ru", "zh-rCN")
  }
  // Compose Preview (AGP 9) renders from the unit-test resource APK
  testOptions {
    unitTests.isIncludeAndroidResources = true
  }
}

kotlin {
  compilerOptions {
    freeCompilerArgs.addAll(
      "-Xwhen-guards",
      "-Xcontext-parameters",
      "-XXLanguage:+PropertyParamAnnotationDefaultTargetMode",
    )
  }
}

room {
  schemaDirectory("$projectDir/schemas")
}

dependencies {
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.ui)
  implementation(libs.androidx.ui.graphics)
  implementation(libs.androidx.material3.android)
  implementation(libs.androidx.ui.tooling.preview)
  debugImplementation(libs.androidx.ui.tooling)
  implementation(libs.bundles.compose.navigation3)
  implementation(libs.androidx.appcompat)
  implementation(libs.androidx.compose.constraintlayout)
  implementation(libs.androidx.material3.icons.extended)
  implementation(libs.androidx.compose.animation.graphics)
  implementation(libs.material)
  implementation(libs.androidx.preferences.ktx)
  implementation(libs.androidx.documentfile)
  implementation(libs.mediasession)
  implementation(libs.saveable)

  implementation(libs.mpv.lib)
  implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
  // YouTube extractor from the NewPipe app (GPL-3.0)
  implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.2")
  // Direct in-app torrent streaming (MIT); 2.1.0-38 is latest supporting minSdk 24
  implementation("org.libtorrent4j:libtorrent4j:2.1.0-38")
  implementation("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-38")
  implementation("org.libtorrent4j:libtorrent4j-android-arm:2.1.0-38")
  debugImplementation("org.libtorrent4j:libtorrent4j-android-x86_64:2.1.0-38")
  coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")

  implementation(libs.metrox.viewmodel.compose)
  implementation(libs.seeker)
  implementation(libs.compose.prefs)
  implementation(libs.bundles.about.libs)
  implementation(libs.simple.icons)

  implementation(libs.room.runtime)
  ksp(libs.room.compiler)
  implementation(libs.room.ktx)

  detektPlugins(libs.detekt.rules.compose)
  detektPlugins(libs.detekt.formatter)

  implementation(libs.kotlinx.immutable.collections)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.truetype.parser)
  implementation(libs.fsaf)
}

detekt {
  parallel = true
  allRules = false
  buildUponDefaultConfig = true
  config.setFrom("$rootDir/config/detekt/detekt.yml")
}

tasks.withType<Detekt>().configureEach {
  // detekt's bundled compiler rejects very new host JDKs as the default target
  jvmTarget = "17"
  setSource(files(project.projectDir))
  exclude("**/build/**")
  reports {
    html.required.set(true)
    markdown.required.set(true)
  }
}

interface InjectedExecOps {
  @get:Inject val execOps: ExecOperations
}

// a source ZIP has no .git folder, so fall back instead of failing the build
fun hasGit() = rootProject.file(".git").exists()
fun getCommitCount(): String = if (hasGit()) runCommand("git", "rev-list", "--count", "HEAD") else "0"
fun getCommitSha(): String = if (hasGit()) runCommand("git", "rev-parse", "--short", "HEAD") else "nogit"

fun runCommand(vararg command: String): String {
  val stdOut = ByteArrayOutputStream()
  val injected = project.objects.newInstance<InjectedExecOps>()

  injected.execOps.exec {
    commandLine(*command)
    standardOutput = stdOut
  }
  return String(stdOut.toByteArray()).trim()
}

aboutLibraries {
  export.excludeFields.add("generated")
}
