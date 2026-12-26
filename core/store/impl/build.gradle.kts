plugins {
  id("voice.library")
}

dependencies {
  implementation(projects.core.initializer)
  implementation(projects.core.store.api)
  implementation(libs.datastore)
}
