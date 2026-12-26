plugins {
  id("voice.library")
}

dependencies {
  implementation(projects.core.data.api)
  api(projects.core.store.api)

  testImplementation(projects.core.store.impl)
}
