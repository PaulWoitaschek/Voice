plugins {
  id("voice.library")
}

dependencies {
  implementation(projects.core.common)
  implementation(libs.compose.runtime)
  api(libs.serialization.json)
}
