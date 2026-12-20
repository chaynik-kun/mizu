import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension

plugins {
	alias(libs.plugins.android.application)
	alias(libs.plugins.composeMultiplatform)
	alias(libs.plugins.composeCompiler)
}

abstract class CopyDiscordNotices : DefaultTask() {
	@get:InputFile
	@get:PathSensitive(PathSensitivity.NONE)
	abstract val inputFile: RegularFileProperty

	@get:OutputDirectory
	abstract val outputDirectory: DirectoryProperty

	@TaskAction
	fun copyNotices() {
		inputFile.get().asFile.copyTo(outputDirectory.file("discord-social-sdk-notices.txt").get().asFile, overwrite = true)
	}
}

val discordSdkDir = providers.gradleProperty("mizuDiscordSdkDir").orNull?.let(rootProject::file)
val discordAar = discordSdkDir?.resolve("lib/release/discord_partner_sdk.aar")
val discordNotices = discordSdkDir?.resolve("License-Notices.txt")
val discordAppId = providers.gradleProperty("mizuDiscordApplicationId").getOrElse("1584215119028686922")
require(discordAppId.isEmpty() || discordAppId.toULongOrNull()?.let { it != 0uL && it.toString() == discordAppId } == true) {
	"mizuDiscordApplicationId must be a nonzero Discord Application ID."
}
val discordNoticeTask = discordSdkDir?.let { sdk ->
	require(discordAar?.isFile == true && discordNotices?.isFile == true) {
		"Expected lib/release/discord_partner_sdk.aar and License-Notices.txt in $sdk."
	}
	tasks.register<CopyDiscordNotices>("copyDiscordSdkNotices") {
		inputFile.set(discordNotices)
		outputDirectory.set(layout.buildDirectory.dir("generated/discordSdk/assets"))
	}
}

extensions.configure<ApplicationExtension> {
	namespace = "chaynik.mizu.androidApp"
	compileSdk {
		version = release(libs.versions.android.compileSdk.get().toInt()) {
			minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
		}
	}

	buildFeatures {
		resValues = true
		buildConfig = true
		prefab = discordAar != null
	}
	if (discordAar != null) {
		ndkVersion = "27.3.13750724"
		externalNativeBuild.cmake {
			path = file("src/discord/cpp/CMakeLists.txt")
			version = "3.22.1"
		}
	}

	defaultConfig {
		applicationId = "chaynik.mizu"
		minSdk = libs.versions.android.minSdk.get().toInt()
		targetSdk = libs.versions.android.targetSdk.get().toInt()
		versionCode = 80
		versionName = "2.0"
		if (discordAar != null) {
			buildConfigField("String", "DISCORD_APPLICATION_ID", "\"$discordAppId\"")
			externalNativeBuild.cmake.arguments.addAll(listOf("-DANDROID_STL=c++_static", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"))
		}

		ndk {
			abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a"))
			val isRelease = System.getenv("RELEASE")?.toBoolean() ?: false
			if (!isRelease) {
				abiFilters.add("x86_64")
			}
		}
	}

	signingConfigs {
		create("release") {
			keyAlias = System.getenv("SIGNING_KEY_ALIAS")
			keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
			storeFile = System.getenv("SIGNING_STORE_FILE")?.let(::File)
			storePassword = System.getenv("SIGNING_STORE_PASSWORD")
		}
	}

	buildTypes {
		val isRelease = System.getenv("RELEASE")?.toBoolean() ?: false
		val hasReleaseSigning = System.getenv("SIGNING_STORE_PASSWORD")?.isNotEmpty() == true

		if (isRelease && !hasReleaseSigning) {
			throw GradleException("Missing keystore in a release workflow!")
		}

		getByName("release") {
			isMinifyEnabled = true
			isDebuggable = false
			isProfileable = false
			isJniDebuggable = false
			isShrinkResources = true
			signingConfig = signingConfigs.getByName(if (hasReleaseSigning) "release" else "debug")
			proguardFiles(
				getDefaultProguardFile("proguard-android-optimize.txt"),
				"proguard-rules.pro"
			)
		}

		getByName("debug") {
			applicationIdSuffix = ".debug"
			resValue("string", "app_name", "Mizu (Dev)")
		}
	}

	packaging {
		resources {
			excludes += "/okhttp3/**"
			excludes += "/*.properties"
			excludes += "/org/antlr/**"
			excludes += "/com/android/tools/smali/**"
			excludes += "/org/eclipse/jgit/**"
			excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
			excludes += "/org/bouncycastle/**"
			excludes += "/META-INF/{AL2.0,LGPL2.1}"
		}
	}

	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_21
		targetCompatibility = JavaVersion.VERSION_21
	}
}

extensions.configure<ApplicationAndroidComponentsExtension> {
	onVariants { variant ->
		val source = if (discordAar != null) "discord" else "noDiscord"
		variant.sources.kotlin?.addStaticSourceDirectory("src/$source/kotlin")
		if (discordNoticeTask != null) {
			variant.sources.manifests.addStaticManifestFile("src/discord/AndroidManifest.xml")
			variant.sources.assets?.addGeneratedSourceDirectory(discordNoticeTask, CopyDiscordNotices::outputDirectory)
		}
		variant.outputs.forEach { output ->
			output.outputFileName.set("Mizu.apk")
		}
	}
	onVariants(selector().withBuildType("release")) {
		it.packaging.resources.excludes.apply {
			add("/**/*.version")
			add("/kotlin-tooling-metadata.json")
			add("/DebugProbesKt.bin")
			add("/**/*.kotlin_builtins")
		}
	}
}

dependencies {
	implementation(projects.composeApp)
	if (discordAar != null) {
		implementation(files(discordAar))
		implementation("androidx.browser:browser:1.8.0")
	}
	implementation(libs.androidx.activity.compose)
	implementation(libs.androidx.core.splashscreen)
	implementation(libs.cmp.material3)
	implementation(libs.koin.android)
	implementation(libs.koin.core)
	implementation(libs.bundles.glance)
	implementation(libs.bundles.coil)
	implementation(libs.bundles.media3)
}