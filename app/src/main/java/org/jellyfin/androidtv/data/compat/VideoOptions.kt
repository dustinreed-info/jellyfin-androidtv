package org.jellyfin.androidtv.data.compat

class VideoOptions : AudioOptions() {
	var audioStreamIndex: Int? = null
	var subtitleStreamIndex: Int? = null
	var alwaysBurnInSubtitleWhenTranscoding: Boolean = false

	/** Whether the server may put the original video and audio in the transcoded stream. */
	var allowStreamCopy: Boolean = true
}
