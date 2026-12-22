package org.jellyfin.androidtv.util

import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.sdk.api.client.exception.ApiClientException
import timber.log.Timber

/**
 * Launch [block] in the lifecycle of the fragment and show a message when a request to the server fails. Exceptions that are not caught
 * in a coroutine crash the app.
 *
 * @param showMessage Use false when the request was not started by the user
 */
fun Fragment.launchApiRequest(
	showMessage: Boolean = true,
	onError: () -> Unit = {},
	block: suspend CoroutineScope.() -> Unit,
) = lifecycleScope.launch {
	try {
		block()
	} catch (err: ApiClientException) {
		Timber.e(err, "Request to server failed")
		if (showMessage) context?.let { context -> Toast.makeText(context, R.string.server_connection_failed, Toast.LENGTH_LONG).show() }
		onError()
	}
}
