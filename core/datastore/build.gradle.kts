plugins {
  id("voice.library")
}

dependencies {
  implementation(libs.datastore)
  api(libs.serialization.json)
}
