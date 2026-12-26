plugins {
  id("voice.feature")
}

dependencies {
  implementation(projects.core.settings.api)
  implementation(projects.core.data.api)
  implementation(projects.core.documentfile)
  implementation(projects.core.scanner)
  implementation(projects.core.featureflag)
  implementation(projects.core.initializer)
  implementation(projects.core.kioskmode)
  implementation(projects.core.analytics.api)
  implementation(projects.core.audiobookshelf.api)
  implementation(projects.core.freebooks)

  implementation(libs.coil)
  implementation(libs.documentFile)
}
