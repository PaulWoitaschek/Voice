plugins {
  id("voice.library")
}

dependencies {
  implementation(projects.core.common)
  api(projects.core.store.api)
  api(projects.core.data.api)
}
