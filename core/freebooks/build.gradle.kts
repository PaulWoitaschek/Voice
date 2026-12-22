plugins {
  id("voice.library")
}

dependencies {
  api(projects.core.data.api)
  api(projects.core.datastore)
  implementation(projects.core.audiobookshelf.api)
  implementation(projects.core.playback.api)
  implementation(projects.core.analytics.api)
  implementation(projects.core.featureflag)
  implementation(projects.core.initializer)
  implementation(projects.core.strings)

  implementation(libs.coil.core)
  implementation(libs.coil.network)
  implementation(libs.okhttp)

  testImplementation(libs.okhttp.mockwebserver)
}
