plugins {
  id("voice.feature")
}

dependencies {
  implementation(projects.core.settings.api)
  implementation(projects.core.analytics.api)

  implementation(libs.coil)
}
