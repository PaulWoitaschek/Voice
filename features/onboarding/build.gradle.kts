plugins {
  id("voice.feature")
}

dependencies {
  implementation(projects.core.store.api)
  implementation(projects.core.analytics.api)

  implementation(libs.coil)
}
