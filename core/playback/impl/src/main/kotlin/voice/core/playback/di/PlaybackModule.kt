package voice.core.playback.di

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaLibraryService
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import voice.core.data.AUDIOBOOKSHELF_SCHEME
import voice.core.data.RSS_SCHEME
import voice.core.logging.api.Logger
import voice.core.playback.Media3AudioOffloadFeatureFlag
import voice.core.playback.history.AutomaticPauseRecorder
import voice.core.playback.history.CommandSourceResolver
import voice.core.playback.misc.VolumeGain
import voice.core.playback.notification.MainActivityIntentProvider
import voice.core.playback.player.DurationInconsistenciesUpdater
import voice.core.playback.player.OnlyAudioRenderersFactory
import voice.core.playback.player.PlaybackLoadErrorPolicy
import voice.core.playback.player.VoicePlayer
import voice.core.playback.player.onAudioSessionIdChanged
import voice.core.playback.player.streamBuffer
import voice.core.playback.playstate.PlayStateDelegatingListener
import voice.core.playback.playstate.PositionUpdater
import voice.core.playback.session.LibrarySessionCallback
import voice.core.playback.session.PlaybackService
import voice.core.playback.stats.ListeningSessionRecorder
import voice.core.strings.R as StringsR

@BindingContainer
@ContributesTo(PlaybackScope::class)
object PlaybackModule {

  @Provides
  @SingleIn(PlaybackScope::class)
  fun mediaSourceFactory(
    context: Context,
    @RemoteMediaDataSource remoteDataSourceFactory: DataSource.Factory,
  ): MediaSource.Factory {
    // platform: schemes the default data source doesn't know, like the ids of server books, go to
    // the remote one
    val dataSourceFactory = DefaultDataSource.Factory(context, remoteDataSourceFactory)
    val extractorsFactory = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
    return DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
      .setLoadErrorHandlingPolicy(PlaybackLoadErrorPolicy())
  }

  @Provides
  @SingleIn(PlaybackScope::class)
  fun player(
    context: Context,
    onlyAudioRenderersFactory: OnlyAudioRenderersFactory,
    mediaSourceFactory: MediaSource.Factory,
    playStateDelegatingListener: PlayStateDelegatingListener,
    positionUpdater: PositionUpdater,
    volumeGain: VolumeGain,
    durationInconsistenciesUpdater: DurationInconsistenciesUpdater,
    automaticPauseRecorder: AutomaticPauseRecorder,
    listeningSessionRecorder: ListeningSessionRecorder,
    media3AudioOffloadFeatureFlag: Media3AudioOffloadFeatureFlag,
  ): ExoPlayer {
    val audioAttributes =
      AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
        .setUsage(C.USAGE_MEDIA)
        .build()

    return ExoPlayer.Builder(context, onlyAudioRenderersFactory, mediaSourceFactory)
      .setAudioAttributes(audioAttributes, true)
      .setHandleAudioBecomingNoisy(true)
      .setWakeMode(C.WAKE_MODE_LOCAL)
      .setMaxSeekToPreviousPositionMs(2_000)
      .setLoadControl(streamBuffer())
      .build()
      .also { player ->
        if (media3AudioOffloadFeatureFlag.get()) {
          player.trackSelectionParameters =
            player.trackSelectionParameters
              .buildUpon()
              .setAudioOffloadPreferences(
                TrackSelectionParameters.AudioOffloadPreferences.Builder()
                  .setAudioOffloadMode(
                    TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED,
                  )
                  .setIsGaplessSupportRequired(true)
                  .setIsSpeedChangeSupportRequired(true)
                  .build(),
              )
              .build()
        }
        playStateDelegatingListener.attachTo(player)
        positionUpdater.attachTo(player)
        durationInconsistenciesUpdater.attachTo(player)
        automaticPauseRecorder.attachTo(player)
        listeningSessionRecorder.attachTo(player)
        player.onAudioSessionIdChanged {
          volumeGain.audioSessionId = it
        }
        player.addListener(
          object : Player.Listener {
            // platform: a server book or a free book streams, and over Wi-Fi that needs the Wi-Fi
            // to stay awake while the screen is off
            override fun onMediaItemTransition(
              mediaItem: MediaItem?,
              reason: Int,
            ) {
              val scheme = mediaItem?.localConfiguration?.uri?.scheme
              val streams =
                scheme == AUDIOBOOKSHELF_SCHEME || scheme == RSS_SCHEME || scheme == "https"
              player.setWakeMode(if (streams) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
            }

            override fun onPlayerError(error: PlaybackException) {
              Logger.w(error, "Playback failed: ${error.errorCodeName}")
            }
          },
        )
      }
  }

  @Provides
  @SingleIn(PlaybackScope::class)
  fun scope(): CoroutineScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

  @Provides
  @SingleIn(PlaybackScope::class)
  fun session(
    service: PlaybackService,
    player: VoicePlayer,
    callback: LibrarySessionCallback,
    mainActivityIntentProvider: MainActivityIntentProvider,
    context: Context,
    commandSourceResolver: CommandSourceResolver,
  ): MediaLibraryService.MediaLibrarySession {
    return MediaLibraryService.MediaLibrarySession.Builder(service, player, callback)
      .setSessionActivity(mainActivityIntentProvider.toCurrentBook())
      .setMediaButtonPreferences(
        listOf(
          CommandButton.Builder(CommandButton.ICON_SKIP_BACK)
            .setDisplayName(context.getString(StringsR.string.playback_action_rewind))
            .setPlayerCommand(Player.COMMAND_SEEK_BACK)
            .setSlots(CommandButton.SLOT_BACK)
            .build(),
          CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD)
            .setDisplayName(context.getString(StringsR.string.playback_action_fast_forward))
            .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
            .setSlots(CommandButton.SLOT_FORWARD)
            .build(),
        ),
      )
      .build()
      .also { commandSourceResolver.session = it }
  }
}
