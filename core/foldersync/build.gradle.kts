plugins {
  id("voice.library")
}

dependencies {
  testImplementation(projects.core.settings.api)
  implementation(projects.core.common)
  implementation(projects.core.data.api)
  implementation(projects.core.initializer)
  implementation(projects.core.playback.api)
  implementation(projects.core.scanner)

  testImplementation(projects.core.playback.impl)
}
