plugins {
  id("voice.feature")
}

dependencies {
  implementation(projects.core.playback.api)
  implementation(projects.core.audiobookshelf.api)
  implementation(projects.core.data.api)
  implementation(projects.core.datastore)
  implementation(projects.core.settings)
  implementation(projects.core.featureflag)
  implementation(projects.core.freebooks)
  implementation(projects.core.kioskmode)
  implementation(projects.core.sleeptimer.api)
  implementation(projects.core.analytics.api)

  implementation(libs.coil)
  implementation(libs.lifecycle.compose)
  implementation(libs.navigation3.ui)
}
