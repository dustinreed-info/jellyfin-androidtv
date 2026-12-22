package org.jellyfin.androidtv.ui.playback.overlay.action

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.playback.PlaybackController
import org.jellyfin.androidtv.ui.playback.overlay.CustomPlaybackTransportControlGlue
import org.jellyfin.androidtv.ui.playback.overlay.SubtitleDelayDialog
import org.jellyfin.androidtv.ui.playback.overlay.VideoPlayerAdapter
import org.jellyfin.androidtv.ui.playback.selectSubtitle
import org.jellyfin.sdk.model.api.MediaStreamType
import timber.log.Timber

class ClosedCaptionsAction(
	context: Context,
	customPlaybackTransportControlGlue: CustomPlaybackTransportControlGlue,
) : CustomAction(context, customPlaybackTransportControlGlue) {
	private companion object {
		// Stream indexes start at 0 and -1 is used for no subtitles
		const val ITEM_NONE = -1
		const val ITEM_DELAY = -2
	}

	private var popup: PopupMenu? = null
	private var delayDialog: SubtitleDelayDialog? = null

	init {
		initializeWithIcon(R.drawable.ic_select_subtitle)
	}

	override fun handleClickAction(
		playbackController: PlaybackController,
		videoPlayerAdapter: VideoPlayerAdapter,
		context: Context,
		view: View,
	) {
		if (playbackController.currentStreamInfo == null) {
			Timber.w("StreamInfo null trying to obtain subtitles")
			Toast.makeText(context, "Unable to obtain subtitle info", Toast.LENGTH_LONG).show()
			return
		}

		videoPlayerAdapter.leanbackOverlayFragment.setFading(false)
		removePopup()
		popup = PopupMenu(context, view, Gravity.END).apply {
			with(menu) {
				var order = 0
				add(0, ITEM_NONE, order++, context.getString(R.string.lbl_none)).apply {
					isChecked = playbackController.subtitleStreamIndex == -1
				}

				for (sub in playbackController.currentMediaSource.mediaStreams.orEmpty()) {
					if (sub.type != MediaStreamType.SUBTITLE) continue

					add(0, sub.index, order++, sub.displayTitle).apply {
						isChecked = sub.index == playbackController.subtitleStreamIndex
					}
				}

				setGroupCheckable(0, true, false)

				if (playbackController.canDelaySubtitles()) add(1, ITEM_DELAY, order++, context.getString(R.string.lbl_subtitle_delay))
			}
			setOnDismissListener {
				// The overlay stays visible until the delay dialog is closed
				if (delayDialog == null) videoPlayerAdapter.leanbackOverlayFragment.setFading(true)
				popup = null
			}
			setOnMenuItemClickListener { item ->
				if (item.itemId == ITEM_DELAY) showDelayDialog(playbackController, videoPlayerAdapter, context)
				else playbackController.selectSubtitle(item.itemId)
				true
			}
		}
		popup?.show()
	}

	private fun showDelayDialog(
		playbackController: PlaybackController,
		videoPlayerAdapter: VideoPlayerAdapter,
		context: Context,
	) {
		videoPlayerAdapter.leanbackOverlayFragment.setFading(false)
		delayDialog = SubtitleDelayDialog(context, playbackController) {
			delayDialog = null
			videoPlayerAdapter.leanbackOverlayFragment.setFading(true)
		}.also { it.show() }
	}

	fun removePopup() {
		popup?.dismiss()
		delayDialog?.dismiss()
	}
}
