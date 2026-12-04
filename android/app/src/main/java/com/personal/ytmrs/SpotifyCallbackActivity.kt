package com.personal.ytmrs

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Spotify's sign-in page ends here: hands the answer over and brings the app back. */
class SpotifyCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SpotifyAuth.init(this)
        intent?.data?.let { SpotifyAuth.onCallback(it) }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        finish()
    }
}
