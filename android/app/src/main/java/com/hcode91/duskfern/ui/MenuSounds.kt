// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** Short, soft menu sounds, made here so no sound files have to ship. */
object MenuSounds {
    enum class Sound(internal val notes: List<Pair<Double, Double>>, internal val decay: Double, internal val level: Double) {
        /** (start in seconds, frequency) */
        Move(listOf(0.0 to 520.0), 70.0, 0.10),
        Confirm(listOf(0.0 to 523.25, 0.055 to 783.99), 26.0, 0.14),
        Back(listOf(0.0 to 587.33, 0.055 to 392.0), 30.0, 0.12),
    }

    /** Off until the launcher turns it on, so nothing sounds during a game. */
    @Volatile var enabled = false

    private const val RATE = 44100
    private val worker by lazy { Executors.newSingleThreadExecutor { Thread(it, "menu-sounds").apply { isDaemon = true } } }
    private val tracks = HashMap<Sound, AudioTrack>()

    fun play(sound: Sound) {
        if (!enabled) return
        worker.execute {
            runCatching {
                val track = tracks.getOrPut(sound) { load(sound) }
                if (track.playState != AudioTrack.PLAYSTATE_STOPPED) track.stop()
                track.reloadStaticData()
                track.play()
            }
        }
    }

    fun play(key: NavKey) = play(
        when (key) {
            NavKey.Confirm, NavKey.Menu, NavKey.Secondary -> Sound.Confirm
            NavKey.Back -> Sound.Back
            else -> Sound.Move
        },
    )

    private fun load(sound: Sound): AudioTrack {
        val samples = ShortArray(RATE / 4) { i ->
            val t = i.toDouble() / RATE
            val value = sound.notes.sumOf { (start, frequency) ->
                val at = t - start
                if (at < 0) 0.0 else min(at / 0.003, 1.0) * exp(-sound.decay * at) *
                    (sin(2 * PI * frequency * at) + 0.25 * sin(4 * PI * frequency * at))
            }
            (value * sound.level * Short.MAX_VALUE).toInt().toShort()
        }
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build()
            .also { it.write(samples, 0, samples.size) }
    }
}
