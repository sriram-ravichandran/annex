plugins { id("com.android.library"); kotlin("android") }
android { namespace = "app.annex.samsung"; compileSdk = 36; defaultConfig { minSdk = 30 }; compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }; kotlinOptions { jvmTarget = "17" } }
val sensorJar = file("libs/samsung-health-sensor-api-1.4.1.jar")
check(sensorJar.exists()) { "Samsung SDK missing. Acquire v1.4.1 under Samsung's terms and place its API jar at samsung/libs/samsung-health-sensor-api-1.4.1.jar. Baseline builds do not need it." }
dependencies { implementation(project(":core")); implementation(files(sensorJar)); implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2") }
