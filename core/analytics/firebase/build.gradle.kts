plugins {
  id("voice.library")
}

dependencies {
  implementation(projects.core.settings.api)
  api(projects.core.analytics.api)
  implementation(projects.core.initializer)
  implementation(libs.firebase.analytics)
}
