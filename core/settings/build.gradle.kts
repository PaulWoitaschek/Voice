plugins {
  id("voice.library")
}

dependencies {
  implementation(projects.core.datastore)

  testImplementation(projects.core.common)
}
