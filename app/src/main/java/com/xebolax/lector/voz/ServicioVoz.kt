package com.xebolax.lector.voz

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.xebolax.lector.R
import com.xebolax.lector.lectura.LectorActivity

/**
 * Estado que ve el sistema. Mientras se lee, si el reproductor se queda sin
 * frases porque el motor tarda en entregar la siguiente (motores lentos como
 * Phonon TTS), dice «cargando» y no «terminado»: con «terminado» Media3 quita
 * el servicio del primer plano y, con la pantalla apagada, Android congela la
 * app y el motor, y la lectura se para sin avisar hasta desbloquear el móvil.
 */
private fun estadoVisto(real: Int): Int =
	if (LectorVoz.leyendo && (real == Player.STATE_ENDED || real == Player.STATE_IDLE)) Player.STATE_BUFFERING else real

/**
 * Pasa los avisos del reproductor con el estado que ve el sistema (estadoVisto).
 * Todos a mano: la delegación de Kotlin («by») no reenvía los métodos por
 * defecto de una interfaz de Java, y los de Player.Listener lo son todos.
 */
@UnstableApi
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
private class Traductor(private val o: Player.Listener) : Player.Listener {
	override fun onPlaybackStateChanged(playbackState: Int) = o.onPlaybackStateChanged(estadoVisto(playbackState))
	override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) = o.onPlayerStateChanged(playWhenReady, estadoVisto(playbackState))
	override fun onEvents(player: Player, events: Player.Events) = o.onEvents(player, events)
	override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = o.onTimelineChanged(timeline, reason)
	override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = o.onMediaItemTransition(mediaItem, reason)
	override fun onTracksChanged(tracks: androidx.media3.common.Tracks) = o.onTracksChanged(tracks)
	override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) = o.onMediaMetadataChanged(mediaMetadata)
	override fun onPlaylistMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) = o.onPlaylistMetadataChanged(mediaMetadata)
	override fun onIsLoadingChanged(isLoading: Boolean) = o.onIsLoadingChanged(isLoading)
	override fun onLoadingChanged(isLoading: Boolean) = o.onLoadingChanged(isLoading)
	override fun onAvailableCommandsChanged(availableCommands: Player.Commands) = o.onAvailableCommandsChanged(availableCommands)
	override fun onTrackSelectionParametersChanged(parameters: androidx.media3.common.TrackSelectionParameters) = o.onTrackSelectionParametersChanged(parameters)
	override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = o.onPlayWhenReadyChanged(playWhenReady, reason)
	override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) = o.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)
	override fun onIsPlayingChanged(isPlaying: Boolean) = o.onIsPlayingChanged(isPlaying)
	override fun onRepeatModeChanged(repeatMode: Int) = o.onRepeatModeChanged(repeatMode)
	override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = o.onShuffleModeEnabledChanged(shuffleModeEnabled)
	override fun onPlayerError(error: androidx.media3.common.PlaybackException) = o.onPlayerError(error)
	override fun onPlayerErrorChanged(error: androidx.media3.common.PlaybackException?) = o.onPlayerErrorChanged(error)
	override fun onPositionDiscontinuity(reason: Int) = o.onPositionDiscontinuity(reason)
	override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) = o.onPositionDiscontinuity(oldPosition, newPosition, reason)
	override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) = o.onPlaybackParametersChanged(playbackParameters)
	override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) = o.onSeekBackIncrementChanged(seekBackIncrementMs)
	override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) = o.onSeekForwardIncrementChanged(seekForwardIncrementMs)
	override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) = o.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)
	override fun onAudioSessionIdChanged(audioSessionId: Int) = o.onAudioSessionIdChanged(audioSessionId)
	override fun onAudioAttributesChanged(audioAttributes: androidx.media3.common.AudioAttributes) = o.onAudioAttributesChanged(audioAttributes)
	override fun onVolumeChanged(volume: Float) = o.onVolumeChanged(volume)
	override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = o.onSkipSilenceEnabledChanged(skipSilenceEnabled)
	override fun onDeviceInfoChanged(deviceInfo: androidx.media3.common.DeviceInfo) = o.onDeviceInfoChanged(deviceInfo)
	override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) = o.onDeviceVolumeChanged(volume, muted)
	override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) = o.onVideoSizeChanged(videoSize)
	override fun onSurfaceSizeChanged(width: Int, height: Int) = o.onSurfaceSizeChanged(width, height)
	override fun onRenderedFirstFrame() = o.onRenderedFirstFrame()
	override fun onCues(cues: MutableList<androidx.media3.common.text.Cue>) = o.onCues(cues)
	override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) = o.onCues(cueGroup)
	override fun onMetadata(metadata: androidx.media3.common.Metadata) = o.onMetadata(metadata)

	// Iguales si envuelven al mismo oyente (así se puede quitar)
	override fun equals(other: Any?) = other is Traductor && other.o == o
	override fun hashCode() = o.hashCode()
}

/**
 * Lectura en voz alta en segundo plano: notificación con controles,
 * pantalla de bloqueo y botones de auriculares o Bluetooth. Usa el mismo
 * reproductor que LectorVoz; reproducir y pausar pasan por LectorVoz (así
 * el estado es siempre el mismo en la app y en la notificación), y
 * siguiente/anterior pasan de frase. Los relojes (Wear OS) muestran los
 * controles solos.
 */
@UnstableApi
class ServicioVoz : MediaSessionService() {

	private var sesion: MediaSession? = null

	override fun onCreate() {
		super.onCreate()
		LectorVoz.iniciar(this)
		val envoltorio = object : ForwardingPlayer(LectorVoz.jugador()) {
			override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
				.addAll(
					Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP,
					Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
					Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
				).build()

			override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

			// La notificación dice lo mismo que la app: "leyendo" aunque calle un momento mientras habla TalkBack
			override fun getPlayWhenReady(): Boolean = LectorVoz.leyendo
			override fun isPlaying(): Boolean = LectorVoz.leyendo && super.getPlaybackState() == Player.STATE_READY
			override fun getPlaybackState(): Int = estadoVisto(super.getPlaybackState())

			// Los avisos del reproductor pasan por aquí para decir el mismo estado que getPlaybackState
			private val traductores = HashMap<Player.Listener, Player.Listener>()
			override fun addListener(listener: Player.Listener) {
				val t = Traductor(listener)
				traductores[listener] = t
				super.addListener(t)
			}
			override fun removeListener(listener: Player.Listener) {
				super.removeListener(traductores.remove(listener) ?: listener)
			}

			override fun play() = LectorVoz.reanudar()
			override fun pause() = LectorVoz.pausar()
			override fun setPlayWhenReady(playWhenReady: Boolean) = if (playWhenReady) LectorVoz.reanudar() else LectorVoz.pausar()
			override fun stop() = LectorVoz.detener()
			override fun seekToNext() = LectorVoz.siguienteFrase()
			override fun seekToNextMediaItem() = LectorVoz.siguienteFrase()
			override fun seekToPrevious() = LectorVoz.anteriorFrase()
			override fun seekToPreviousMediaItem() = LectorVoz.anteriorFrase()

			// La lista de frases la lleva LectorVoz: otros controles no pueden cambiarla
			override fun setMediaItems(mediaItems: MutableList<MediaItem>) = Unit
			override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) = Unit
			override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) = Unit
			override fun setMediaItem(mediaItem: MediaItem) = Unit
			override fun addMediaItems(mediaItems: MutableList<MediaItem>) = Unit
			override fun addMediaItems(index: Int, mediaItems: MutableList<MediaItem>) = Unit
			override fun prepare() = Unit
		}
		sesion = MediaSession.Builder(this, envoltorio).setId("voz").also { s -> abrir()?.let { s.setSessionActivity(it) } }.build()
		LectorVoz.registrar(alCambiar)
		setMediaNotificationProvider(
			DefaultMediaNotificationProvider.Builder(this)
				.setChannelId("lectura_voz")
				.setChannelName(R.string.canal_voz)
				.build()
		)
	}

	/** Tocar la notificación vuelve a lo que se lee (un libro o una noticia). */
	private fun abrir(): PendingIntent? {
		val i = com.xebolax.lector.audio.Sonando.pantalla(this, com.xebolax.lector.audio.Sonando.Fuente.VOZ) ?: return null
		return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
	}

	private var ultimoAbrir: Any? = null
	private val alCambiar = LectorVoz.Oyente {
		val clave = LectorVoz.volver?.toUri(0) ?: LectorVoz.libro
		if (clave != ultimoAbrir) {
			ultimoAbrir = clave
			abrir()?.let { sesion?.setSessionActivity(it) }
		}
	}

	override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = sesion

	override fun onTaskRemoved(rootIntent: Intent?) {
		// Si se cierra la app desde Recientes sin estar leyendo, se cierra también el servicio
		if (!LectorVoz.leyendo) stopSelf()
	}

	override fun onDestroy() {
		LectorVoz.desregistrar(alCambiar)
		// El reproductor es de LectorVoz: solo se suelta la sesión
		sesion?.release()
		sesion = null
		super.onDestroy()
	}
}
