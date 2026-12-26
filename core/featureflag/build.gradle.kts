plugins {
  id("voice.library")
}

dependencies {
  api(projects.core.settings.api)
  implementation(projects.core.analytics.api)
  implementation(projects.core.initializer)
  implementation(projects.core.remoteconfig.api)

  testImplementation(projects.core.settings.impl)
}
