// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ps4

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** A short two-note chime for an earned trophy, made here so no sound file has to ship. */
object TrophyChime {
    private const val RATE = 44100

    /** Plays the chime and returns when it has ended; call it off the main thread. */
    fun play() {
        val samples = ShortArray(RATE * 9 / 10) { i ->
            val t = i.toDouble() / RATE
            val value = note(t, 659.25) + note(t - 0.13, 987.77)
            (value * 0.28 * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build())
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build()
        try {
            track.write(samples, 0, samples.size)
            track.play()
            Thread.sleep(1000)
        } finally {
            track.release()
        }
    }

    private fun note(t: Double, frequency: Double): Double {
        if (t < 0) return 0.0
        val fade = min(t / 0.005, 1.0) * exp(-5.0 * t)
        return fade * (sin(2 * PI * frequency * t) + 0.3 * sin(4 * PI * frequency * t))
    }
}
