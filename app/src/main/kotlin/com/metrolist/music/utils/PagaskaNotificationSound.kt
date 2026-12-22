package com.metrolist.music.utils

import android.app.NotificationChannel
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import com.metrolist.music.R

/**
 * The one signature sound for every Pagaska alert notification.
 *
 * Ongoing notifications (media playback, download progress, recognition
 * listening) deliberately do not use this: they are status, not alerts,
 * and must stay silent.
 *
 * A channel's sound cannot be changed by the app once the channel exists
 * on a user's phone, so alert channels that already shipped use a new
 * versioned channel id when they adopt this sound.
 */
object PagaskaNotificationSound {
    fun uri(context: Context): Uri =
        Uri.parse("android.resource://${context.packageName}/${R.raw.pagaska_notification}")

    private fun audioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    fun applyTo(channel: NotificationChannel, context: Context) {
        channel.setSound(uri(context), audioAttributes())
    }
}
