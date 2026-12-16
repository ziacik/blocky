import org.gradle.api.tasks.compile.JavaCompile

plugins {
	id("com.android.application")
	id("org.jetbrains.kotlin.plugin.compose")
}

val categorizationEndpoint = providers.gradleProperty("BLOCKY_CATEGORIZATION_ENDPOINT")
	.orElse(providers.environmentVariable("BLOCKY_CATEGORIZATION_ENDPOINT"))
	.getOrElse("")
val escapedCategorizationEndpoint = categorizationEndpoint
	.replace("\\", "\\\\")
	.replace("\"", "\\\"")
val quotedCategorizationEndpoint = "\"" + escapedCategorizationEndpoint + "\""

val openAiApiKey = providers.gradleProperty("OPENAI_API_KEY")
	.orElse(providers.environmentVariable("OPENAI_API_KEY"))
	.getOrElse("")
val escapedOpenAiApiKey = openAiApiKey
	.replace("\\", "\\\\")
	.replace("\"", "\\\"")
val quotedOpenAiApiKey = "\"" + escapedOpenAiApiKey + "\""

android {
	namespace = "com.ziacik.blocky"
	compileSdk = 37

	defaultConfig {
		applicationId = "com.ziacik.blocky"
		minSdk = 26
		targetSdk = 37
		versionCode = 1
		versionName = "0.1.0"

		testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
		buildConfigField("String", "CATEGORIZATION_ENDPOINT", quotedCategorizationEndpoint)
		buildConfigField("String", "OPENAI_API_KEY", quotedOpenAiApiKey)
	}

	buildFeatures {
		compose = true
		buildConfig = true
	}

	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_17
		targetCompatibility = JavaVersion.VERSION_17
	}

	lint {
		warningsAsErrors = true
		abortOnError = true
		disable += "AndroidGradlePluginVersion"
	}
}

kotlin {
	compilerOptions {
		allWarningsAsErrors.set(true)
	}
}

tasks.withType<JavaCompile>().configureEach {
	options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

dependencies {
	val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
	implementation(composeBom)
	androidTestImplementation(composeBom)

	implementation("androidx.activity:activity-compose:1.13.0")
	implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
	implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
	implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
	implementation("androidx.work:work-runtime-ktx:2.12.0")
	implementation("androidx.compose.material3:material3")
	implementation("androidx.compose.material:material-icons-extended")
	implementation("androidx.compose.ui:ui")
	implementation("androidx.compose.ui:ui-tooling-preview")
	debugImplementation("androidx.compose.ui:ui-tooling")

	implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
	implementation("com.google.android.gms:play-services-auth:22.0.0")
	implementation("com.google.mlkit:barcode-scanning:17.3.0")
	implementation("com.google.mlkit:text-recognition:16.0.1")
	implementation("com.tom-roush:pdfbox-android:2.0.27.0") {
		// Receipts are unencrypted; omit unused crypto providers (and their unsafe TLS implementations).
		exclude(group = "org.bouncycastle")
	}

	testImplementation("junit:junit:4.13.2")
	testImplementation("org.json:json:20261213")
	testImplementation("org.robolectric:robolectric:4.18.1")
}
