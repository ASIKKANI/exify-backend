plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
  application
}

kotlin {
  jvmToolchain(17)
}

application {
  mainClass.set("com.exify.relay.RelayServerMainKt")
}

dependencies {
  implementation(project(":sync-protocol"))
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.ktor.server.core)
  implementation(libs.ktor.server.cio)
  implementation(libs.ktor.server.websockets)

  testImplementation(libs.junit)
}
