package voice.core.ui

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.settings.SettingFactory

@RunWith(AndroidJUnit4::class)
class UiStoreMigrationTest {

  private val application: Application = ApplicationProvider.getApplicationContext()
  private val sharedPreferences: SharedPreferences =
    application.getSharedPreferences("prefs", Context.MODE_PRIVATE)
  private val TestScope.factory
    get() = SettingFactory(backgroundScope, application, lazyOf(sharedPreferences), Json.Default)

  @Test
  fun `creating theme and grid settings leaves legacy preferences unopened`() = runTest {
    val preferences = lazy { sharedPreferences }
    val factory = SettingFactory(backgroundScope, application, preferences, Json.Default)
    val theme = ThemeModeStore(factory)
    val grid = GridModeStore(factory)
    assertEquals(false, preferences.isInitialized())

    assertEquals(ThemeMode.FollowSystem, theme.await())
    assertEquals(GridMode.FOLLOW_DEVICE, grid.await())
    assertEquals(true, preferences.isInitialized())
  }

  @Test
  fun `legacy darkTheme true migrates to dark and cleans up`() = runTest {
    sharedPreferences.edit { putBoolean("darkTheme", true) }

    assertEquals(expected = ThemeMode.Dark, actual = ThemeModeStore(factory).await())
    assertEquals(expected = false, actual = sharedPreferences.contains("darkTheme"))
  }

  @Test
  fun `legacy darkTheme false migrates to light and cleans up`() = runTest {
    sharedPreferences.edit { putBoolean("darkTheme", false) }

    assertEquals(expected = ThemeMode.Light, actual = ThemeModeStore(factory).await())
    assertEquals(expected = false, actual = sharedPreferences.contains("darkTheme"))
  }

  @Test
  fun `legacy darkTheme DataStore migrates and cleans up`() = runTest {
    val oldDataStoreFile = File(application.filesDir, "datastore/darkTheme")
    oldDataStoreFile.parentFile!!.mkdirs()
    oldDataStoreFile.writeText("true")

    assertEquals(expected = ThemeMode.Dark, actual = ThemeModeStore(factory).await())
    assertEquals(expected = false, actual = oldDataStoreFile.exists())
  }

  @Test
  fun `defaults are used when SharedPreferences empty`() = runTest {
    assertEquals(expected = ThemeMode.FollowSystem, actual = ThemeModeStore(factory).await())
    assertEquals(
      expected = ThemeColorScheme.VoiceBlue,
      actual = ThemeColorSchemeStore(factory).await(),
    )
  }

  @Test
  fun `migrates LIST from SharedPreferences and cleans up`() = runTest {
    sharedPreferences.edit { putString("gridView", "LIST") }

    assertEquals(expected = GridMode.LIST, actual = GridModeStore(factory).await())
    assertEquals(expected = false, actual = sharedPreferences.contains("gridView"))
  }

  @Test
  fun `migrates GRID from SharedPreferences and cleans up`() = runTest {
    sharedPreferences.edit { putString("gridView", "GRID") }

    assertEquals(expected = GridMode.GRID, actual = GridModeStore(factory).await())
    assertEquals(expected = false, actual = sharedPreferences.contains("gridView"))
  }

  @Test
  fun `falls back to FOLLOW_DEVICE when key missing`() = runTest {
    assertEquals(expected = GridMode.FOLLOW_DEVICE, actual = GridModeStore(factory).await())
    assertEquals(expected = false, actual = sharedPreferences.contains("gridView"))
  }

  @Test
  fun `falls back to FOLLOW_DEVICE on unknown legacy value and cleans up`() = runTest {
    sharedPreferences.edit { putString("gridView", "UNKNOWN") }

    assertEquals(expected = GridMode.FOLLOW_DEVICE, actual = GridModeStore(factory).await())
    assertEquals(expected = false, actual = sharedPreferences.contains("gridView"))
  }
}
