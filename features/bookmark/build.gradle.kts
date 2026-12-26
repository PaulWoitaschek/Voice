plugins {
  id("voice.feature")
}

dependencies {
  implementation(projects.core.playback.api)
  implementation(projects.core.sleeptimer.api)
  implementation(projects.core.data.api)
  implementation(projects.core.settings.api)
  implementation(projects.core.featureflag)
  implementation(projects.core.kioskmode)
  implementation(projects.core.analytics.api)

  implementation(libs.lifecycle.compose)
}
