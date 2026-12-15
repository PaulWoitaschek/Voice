plugins {
  id("voice.feature")
}

dependencies {
  implementation(projects.core.analytics.api)
  implementation(projects.core.freebooks)

  implementation(libs.coil)
  implementation(libs.navigation3.ui)
}
