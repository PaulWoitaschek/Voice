plugins {
  id("voice.library")
}

dependencies {
  api(projects.core.datastore)
  implementation(projects.core.analytics.api)
  implementation(projects.core.initializer)
  implementation(projects.core.remoteconfig.api)
  implementation(libs.datastore)
}
