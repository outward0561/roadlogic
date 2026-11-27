package dev.roadlogic.app.junctions

import android.content.Context
import java.time.ZoneId

/** Stores only local aggregate statistics. No fixes or individual crossing times are kept. */
internal class SignalWaitStore(context: Context) {
    private val preferences = context.getSharedPreferences("signal_wait_aggregates", Context.MODE_PRIVATE)

    fun expectedWait(approach: SignalApproach, atMillis: Long, defaultSeconds: Int): Double? =
        read(SignalWaitBucket.from(approach, atMillis, ZoneId.systemDefault()).storageKey)
            ?.estimate(defaultSeconds, atMillis)

    fun add(observation: SignalWaitObservation) {
        val key = SignalWaitBucket.from(observation.approach, observation.arrivedMillis, ZoneId.systemDefault()).storageKey
        val old = read(key)?.takeIf {
            observation.arrivedMillis - it.updatedMillis in 0..SignalWaitStats.MAX_AGE_MILLIS
        }
        val stats = (old ?: SignalWaitStats(0, 0.0, 0L)).add(observation)
        val editor = preferences.edit().putString(key, "${stats.samples},${stats.meanSeconds},${stats.updatedMillis}")
        if (old == null) {
            val stored = preferences.all.keys.filter { it != key }
                .map { it to (read(it)?.updatedMillis ?: 0L) }
                .sortedByDescending { it.second }
            stored.drop(1023).forEach { (id, _) -> editor.remove(id) }
        }
        editor.apply()
    }

    fun clear() {
        preferences.edit().clear().apply()
    }

    private fun read(key: String): SignalWaitStats? {
        val fields = preferences.getString(key, null)?.split(',') ?: return null
        if (fields.size != 3) return null
        val samples = fields[0].toIntOrNull()?.takeIf { it in 1..50 } ?: return null
        val seconds = fields[1].toDoubleOrNull()?.takeIf { it in 0.0..120.0 } ?: return null
        val timestamp = fields[2].toLongOrNull() ?: return null
        return SignalWaitStats(samples, seconds, timestamp)
    }
}
