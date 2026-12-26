plugins {
  id("voice.feature")
}

dependencies {
  implementation(projects.core.settings.api)
  implementation(projects.core.analytics.api)
  implementation(projects.core.freebooks)

  implementation(libs.coil)
  implementation(libs.lifecycle.compose)
  implementation(libs.media3.exoplayer)
  implementation(libs.navigation3.ui)
}
