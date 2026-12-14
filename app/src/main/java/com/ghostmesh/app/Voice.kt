package com.ghostmesh.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

/**
 * Voice notes as raw PCM held in RAM only. No audio file is ever written.
 * 16 kHz mono 16-bit: a 30-second note is about 960 KB before encryption.
 */
object Voice {
    const val SAMPLE_RATE = 16000
    const val MAX_SECONDS = 60

    @Volatile
    private var recording = false
    private var recordThread: Thread? = null
    private var audioRecord: AudioRecord? = null

    val isRecording: Boolean get() = recording

    @SuppressLint("MissingPermission") // caller checks RECORD_AUDIO first
    fun startRecording(onDone: (pcm: ByteArray, durationSec: Int) -> Unit, onError: (String) -> Unit) {
        if (recording) return
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            onError("Microphone is not available on this phone.")
            return
        }
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, SAMPLE_RATE)
            )
        } catch (e: Exception) {
            onError("Microphone could not start.")
            return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            onError("Microphone could not start. Check the microphone permission.")
            return
        }
        audioRecord = recorder
        recording = true
        recordThread = thread(name = "ghostmesh-voice") {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            val maxBytes = SAMPLE_RATE * 2 * MAX_SECONDS
            try {
                recorder.startRecording()
                while (recording && out.size() < maxBytes) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) out.write(buffer, 0, read)
                }
            } catch (e: Exception) {
                // fall through with whatever was captured
            } finally {
                try { recorder.stop() } catch (e: Exception) { /* already stopped */ }
                recorder.release()
                if (audioRecord === recorder) audioRecord = null
                recording = false
            }
            val pcm = out.toByteArray()
            val seconds = (pcm.size / (SAMPLE_RATE * 2)).coerceAtLeast(1)
            onDone(pcm, seconds)
        }
    }

    fun stopRecording() {
        recording = false
    }

    fun play(pcm: ByteArray, onDone: () -> Unit) {
        thread(name = "ghostmesh-play") {
            var track: AudioTrack? = null
            try {
                track = AudioTrack(
                    AudioManager.STREAM_MUSIC, SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    pcm.size, AudioTrack.MODE_STATIC
                )
                track.write(pcm, 0, pcm.size)
                track.play()
                val durationMs = pcm.size * 1000L / (SAMPLE_RATE * 2)
                Thread.sleep(durationMs + 150)
            } catch (e: Exception) {
                // playback failure is non-fatal
            } finally {
                try { track?.stop() } catch (e: Exception) { /* ignore */ }
                track?.release()
                onDone()
            }
        }
    }
}
