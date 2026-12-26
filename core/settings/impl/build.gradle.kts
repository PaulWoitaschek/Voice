plugins {
  id("voice.library")
}

dependencies {
  implementation(projects.core.settings.api)
  implementation(libs.datastore)
}
