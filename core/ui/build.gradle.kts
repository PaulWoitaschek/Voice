plugins {
  id("voice.library")
  id("voice.compose")
}

dependencies {
  implementation(libs.appCompat)
  api(projects.core.data.api)
  api(projects.core.datastore)
  api(projects.core.settings)
  implementation(projects.core.initializer)
  implementation(projects.core.strings)
  implementation(libs.lifecycle.compose)
  implementation(libs.materialKolor)
  implementation(libs.coil)
  implementation(libs.coil.network)
  implementation(libs.navigation3.ui)
}
