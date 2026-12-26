plugins {
  id("voice.library")
}

dependencies {
  implementation(projects.core.settings.api)
  implementation(projects.core.common)
  implementation(projects.core.initializer)
  implementation(projects.core.data.api)
  implementation(projects.core.audiobookshelf.api)
  implementation(libs.datastore)

  testImplementation(projects.core.featureflag)
  testImplementation(projects.core.remoteconfig.api)
}
