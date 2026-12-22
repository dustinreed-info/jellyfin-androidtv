package org.jellyfin.androidtv.ui.playback.overlay

import android.app.AlertDialog
import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.playback.PlaybackController

/**
 * Changes the subtitle delay while the video keeps playing, so the result is visible right away.
 */
class SubtitleDelayDialog(
	private val context: Context,
	private val playbackController: PlaybackController,
	private val onDismiss: () -> Unit,
) {
	private companion object {
		val STEPS = intArrayOf(-1000, -100, 100, 1000)
	}

	private val valueView = TextView(context).apply {
		gravity = Gravity.CENTER
		setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
	}

	private val buttons = STEPS.map { step ->
		Button(context).apply {
			text = format(step)
			setOnClickListener { setDelay(playbackController.subtitleDelay + step) }
		}
	}

	private val dialog = AlertDialog.Builder(context)
		.setTitle(R.string.lbl_subtitle_delay)
		.setView(LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			addView(valueView)
			addView(LinearLayout(context).apply {
				gravity = Gravity.CENTER
				buttons.forEach(::addView)
			})
		})
		.setNeutralButton(R.string.lbl_Reset) { _, _ -> setDelay(0) }
		.setPositiveButton(R.string.lbl_ok, null)
		.setOnDismissListener { onDismiss() }
		.create()

	fun show() {
		update()

		dialog.window?.apply {
			// Keep the video and the subtitles at the bottom visible
			clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
			setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
		}
		dialog.show()
		buttons[STEPS.indexOf(100)].requestFocus()
	}

	fun dismiss() = dialog.dismiss()

	private fun setDelay(milliseconds: Int) {
		playbackController.subtitleDelay = milliseconds
		update()
	}

	private fun update() {
		valueView.text = format(playbackController.subtitleDelay)
	}

	private fun format(milliseconds: Int) = when (milliseconds) {
		0 -> context.getString(R.string.subtitle_delay_none)
		else -> context.getString(R.string.subtitle_delay_seconds, milliseconds / 1000f)
	}
}
