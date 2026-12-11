package com.tossfront.launcher.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import com.tossfront.launcher.AlarmTriggerReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.time.ZonedDateTime

class AlarmAudioPlayer(private val context: Context) {
    private var mediaPlayer: MediaPlayer? = null
    private var toneGenerator: ToneGenerator? = null
    private var volumeRampJob: Job? = null
    private var toneLoopJob: Job? = null
    private var autoStopJob: Job? = null

    fun start(scope: CoroutineScope, onAutoTimeout: (() -> Unit)? = null) {
        stop()

        ensureAudibleAlarmStreamVolume()
        startVibration()

        val startedMedia = tryStartMediaPlayer(scope)
        if (!startedMedia) {
            startFallbackTone(scope)
        }

        // Safety auto-stop after 10 minutes
        autoStopJob = scope.launch(Dispatchers.Main) {
            delay(10 * 60 * 1000L)
            stop()
            onAutoTimeout?.invoke()
        }
    }

    fun stop() {
        volumeRampJob?.cancel()
        volumeRampJob = null
        toneLoopJob?.cancel()
        toneLoopJob = null
        autoStopJob?.cancel()
        autoStopJob = null

        runCatching {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.reset()
                mp.release()
            }
        }
        mediaPlayer = null

        runCatching {
            toneGenerator?.stopTone()
            toneGenerator?.release()
        }
        toneGenerator = null

        stopVibration()
    }

    private fun ensureAudibleAlarmStreamVolume() {
        runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val cur = am.getStreamVolume(AudioManager.STREAM_ALARM)
            if (max > 0 && cur < (max / 2).coerceAtLeast(1)) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, (max * 0.7f).toInt().coerceAtLeast(1), 0)
            }
        }
    }

    private fun tryStartMediaPlayer(scope: CoroutineScope): Boolean {
        val candidateUris = buildList<Uri> {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)?.let { add(it) }
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)?.let { add(it) }
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)?.let { add(it) }
            listOf(
                "/product/media/audio/alarms/Hassium.ogg",
                "/product/media/audio/alarms/CyanAlarm.ogg",
                "/product/media/audio/alarms/Argon.ogg",
                "/product/media/audio/alarms/Alarm_Beep_03.ogg"
            ).forEach { path ->
                val f = File(path)
                if (f.exists() && f.canRead()) add(Uri.fromFile(f))
            }
        }

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        for (uri in candidateUris) {
            val ok = runCatching {
                val mp = MediaPlayer().apply {
                    setAudioAttributes(attrs)
                    setDataSource(context, uri)
                    isLooping = true
                    setVolume(0.28f, 0.28f)
                    prepare()
                    start()
                }
                mediaPlayer = mp
                // Smooth gentle volume fade-in over 6 seconds
                volumeRampJob = scope.launch(Dispatchers.Main) {
                    val steps = 12
                    for (i in 1..steps) {
                        if (!isActive) break
                        delay(500L)
                        val vol = (0.28f + (0.72f * i / steps)).coerceIn(0.28f, 1.0f)
                        runCatching { mediaPlayer?.setVolume(vol, vol) }
                    }
                }
                Log.i(TAG, "Alarm sound started with uri=$uri")
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    private fun startFallbackTone(scope: CoroutineScope) {
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, 95)
            toneGenerator = tg
            toneLoopJob = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    runCatching { tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 600) }
                    delay(1000L)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun startVibration() {
        runCatching {
            val vib = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (!vib.hasVibrator()) return
            val pattern = longArrayOf(0L, 500L, 500L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                vib.vibrate(pattern, 0)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun stopVibration() {
        runCatching {
            val vib = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            vib.cancel()
        }
    }

    companion object {
        private const val TAG = "FrontAlarmAudio"
    }
}

object AlarmScheduler {
    private const val REQ_CODE_ALARM = 41081

    fun scheduleNext(context: Context, alarms: List<LauncherAlarm>, snoozeUntilMs: Long?) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val now = ZonedDateTime.now()
        val nowMs = now.toInstant().toEpochMilli()

        val nextEntry: Triple<Long, String, String>? = when {
            snoozeUntilMs != null && snoozeUntilMs > nowMs -> {
                Triple(snoozeUntilMs, "snooze", "스누즈 알람")
            }
            else -> {
                alarms
                    .mapNotNull { alarm ->
                        alarm.nextTrigger(now)?.let { trigger ->
                            Triple(trigger.toInstant().toEpochMilli(), alarm.id, alarm.label)
                        }
                    }
                    .minByOrNull { it.first }
            }
        }

        val intent = Intent(context, AlarmTriggerReceiver::class.java).apply {
            action = AlarmTriggerReceiver.ACTION_TRIGGER_ALARM
            if (nextEntry != null) {
                putExtra(AlarmTriggerReceiver.EXTRA_ALARM_ID, nextEntry.second)
                putExtra(AlarmTriggerReceiver.EXTRA_ALARM_LABEL, nextEntry.third)
            }
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            REQ_CODE_ALARM,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        if (nextEntry == null) {
            runCatching { am.cancel(pendingIntent) }
            return
        }

        val triggerAtMs = nextEntry.first
        runCatching {
            val info = AlarmManager.AlarmClockInfo(triggerAtMs, pendingIntent)
            am.setAlarmClock(info, pendingIntent)
        }.onFailure {
            runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            }
        }
    }
}
