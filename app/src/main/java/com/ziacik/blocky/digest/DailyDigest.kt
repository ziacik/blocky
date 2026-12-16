package com.ziacik.blocky.digest

import android.accounts.Account
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.ziacik.blocky.data.BlockyDatabase
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val GMAIL_SEND = "https://www.googleapis.com/auth/gmail.send"
private const val WORK = "blocky-daily-dotmail"
private const val IMMEDIATE_WORK = "blocky-dotmail-now"
internal const val DIGEST_PREFS = "daily-dotmail"
private val stateLock = Any()

// The worker must confirm the reservation reached disk before transmitting the CSV.
// apply() is asynchronous and the KTX edit helper does not return commit's result.
@SuppressLint("ApplySharedPref", "UseKtx")
private inline fun SharedPreferences.commitDigestEdit(block: SharedPreferences.Editor.() -> Unit): Boolean =
	edit().apply(block).commit()

internal fun digestRequest(sender: String): AuthorizationRequest = AuthorizationRequest.builder()
	.setAccount(Account(sender, "com.google"))
	.setRequestedScopes(listOf(Scope(GMAIL_SEND)))
	.setOptOutIncludingGrantedScopes(true)
	.build()

internal fun AuthorizationResult.digestToken(): String? =
	accessToken?.takeIf { !hasResolution() && GMAIL_SEND in grantedScopes }

internal class DigestSettings(private val context: Context) {
	val state = context.getSharedPreferences(DIGEST_PREFS, Context.MODE_PRIVATE)

	fun enable(sender: String, recipient: String): Boolean {
		val saved = synchronized(stateLock) {
			state.commitDigestEdit {
				if (sender != state.getString("sender", null) || recipient != state.getString("recipient", null)) {
					remove("known").remove("startDay").remove("lastSentAt").remove("lastSentCount")
				}
				if (!state.getBoolean("active", false)) remove("startDay")
				putString("sender", sender).putString("recipient", recipient)
					.putString("session", UUID.randomUUID().toString()).putBoolean("active", true)
					.remove("status")
			}
		}
		if (saved) ensureScheduled()
		return saved
	}

	fun disable(): Boolean {
		val saved = synchronized(stateLock) { state.commitDigestEdit { putBoolean("active", false) } }
		if (saved) {
			val manager = WorkManager.getInstance(context)
			manager.cancelUniqueWork(WORK)
			manager.cancelUniqueWork(IMMEDIATE_WORK)
		}
		return saved
	}

	fun includeHistory(): Boolean = synchronized(stateLock) {
		state.getBoolean("active", false) && state.getString("status", null) == null &&
			state.commitDigestEdit {
				remove("startDay").putString("session", UUID.randomUUID().toString())
			}
	}

	fun requestNow(): Boolean {
		if (!state.getBoolean("active", false) || state.getString("status", null) != null ||
			!isDigestDue(LocalDate.now(), state.getString("lastDay", null))
		) return false
		val work = OneTimeWorkRequestBuilder<DailyDigestWorker>()
			.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
			.build()
		WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.KEEP, work)
		return true
	}

	fun ensureScheduled() {
		if (!state.getBoolean("active", false)) return
		val work = PeriodicWorkRequestBuilder<DailyDigestWorker>(1, TimeUnit.DAYS)
			.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
			.build()
		WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, work)
	}
}

class DailyDigestWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
	override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
		val state = DigestSettings(applicationContext).state
		fun current(session: String): Boolean =
			state.getBoolean("active", false) && state.getString("session", null) == session

		val session = state.getString("session", null) ?: return@withContext Result.success()
		if (!current(session) || state.getString("status", null) != null) return@withContext Result.success()
		val sender = state.getString("sender", null)?.takeIf(::validDigestEmail) ?: return@withContext Result.failure()
		val recipient = state.getString("recipient", null)?.takeIf(::validDigestEmail) ?: return@withContext Result.failure()
		val startDay = state.getString("startDay", null)
		val zone = ZoneId.systemDefault()
		val today = LocalDate.now(zone)
		val oldDay = state.getString("lastDay", null)
		if (!isDigestDue(today, oldDay)) return@withContext Result.success()

		val known = state.getStringSet("known", emptySet()).orEmpty().toSet()
		val receipts = BlockyDatabase(applicationContext).use { db ->
			db.receiptSummariesBetween(
				digestStartInclusive(startDay, zone),
				today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
				limit = Int.MAX_VALUE,
			).mapNotNull { db.receipt(it.id) }
		}
		val payload = DigestPayload.create(receipts, zone, known)
		if (payload.fingerprints.isEmpty()) return@withContext Result.success()

		val auth = suspendCancellableCoroutine { continuation ->
			Identity.getAuthorizationClient(applicationContext).authorize(digestRequest(sender))
				.addOnCompleteListener { task ->
					continuation.resume(task)
				}
		}
		val token = if (auth.isSuccessful) auth.result.digestToken() else null
		if (token == null) {
			val code = (auth.exception as? ApiException)?.statusCode
			if (code == CommonStatusCodes.NETWORK_ERROR || code == CommonStatusCodes.TIMEOUT) return@withContext Result.retry()
			val recorded = synchronized(stateLock) {
				!current(session) || state.commitDigestEdit { putString("status", "auth") }
			}
			return@withContext if (recorded) Result.success() else Result.retry()
		}

		val request = gmailMessage(sender, recipient, today, payload.csv)
		val changed = payload.fingerprints.map { it.substringBefore(':') }.toSet()
		val updated = known.filterNot { it.substringBefore(':') in changed }.toSet() + payload.fingerprints
		val code = try {
			postGmail(token, request) { output ->
				// Bind the durable reservation to the actual payload write. Disable either
				// commits first or waits until the payload is already in flight.
				synchronized(stateLock) {
					if (!current(session) || state.getString("recipient", null) != recipient ||
						state.getString("sender", null) != sender || state.getString("status", null) != null ||
						!isDigestDue(today, state.getString("lastDay", null))
					) return@synchronized false
					val reserved = state.commitDigestEdit {
						putStringSet("known", updated)
							.putString("lastDay", today.toString()).putString("status", "uncertain")
					}
					if (!reserved) throw IOException("Could not save digest delivery attempt")
					output.write(request)
					output.close()
					true
				}
			} ?: return@withContext Result.success()
		} catch (_: IOException) {
			return@withContext if (state.getString("status", null) == "uncertain") Result.success() else Result.retry()
		}
		val rejected = code in setOf(400, 401, 403, 404, 413, 429)
		val saved = synchronized(stateLock) {
			current(session) && state.commitDigestEdit {
				when {
					code in 200..299 -> remove("status").putLong("lastSentAt", System.currentTimeMillis())
						.putInt("lastSentCount", payload.fingerprints.size)
					rejected -> {
						putStringSet("known", known).putString("lastDay", oldDay)
						when (code) {
							401, 403 -> putString("status", "auth")
							429 -> remove("status")
							else -> putString("status", "rejected")
						}
					}
				}
			}
		}
		if (saved && code == 429) Result.retry() else Result.success()
	}
}

private fun gmailMessage(sender: String, recipient: String, date: LocalDate, csv: String): ByteArray {
	val boundary = UUID.randomUUID().toString()
	val base64 = Base64.getMimeEncoder()
	val subject = "[Dotmail Digest] Bločky $date"
	val mime = listOf(
		"From: $sender", "To: $recipient",
		"Subject: =?UTF-8?B?${Base64.getEncoder().encodeToString(subject.toByteArray(Charsets.UTF_8))}?=",
		"MIME-Version: 1.0", "Content-Type: multipart/mixed; boundary=\"$boundary\"", "",
		"--$boundary", "Content-Type: text/plain; charset=UTF-8", "", "Daily Blocky CSV digest.", "",
		"--$boundary", "Content-Type: text/csv; charset=UTF-8", "Content-Transfer-Encoding: base64",
		"Content-Disposition: attachment; filename=\"blocky-$date.csv\"", "",
		base64.encodeToString(csv.toByteArray(Charsets.UTF_8)), "--$boundary--", "",
	).joinToString("\r\n")
	return JSONObject().put("raw", Base64.getUrlEncoder().withoutPadding().encodeToString(mime.toByteArray(Charsets.UTF_8)))
		.toString().toByteArray(Charsets.UTF_8)
}

private fun postGmail(token: String, request: ByteArray, write: (java.io.OutputStream) -> Boolean): Int? {
	val connection = URL("https://gmail.googleapis.com/gmail/v1/users/me/messages/send").openConnection() as HttpURLConnection
	return try {
		connection.instanceFollowRedirects = false
		connection.connectTimeout = 20_000
		connection.readTimeout = 20_000
		connection.requestMethod = "POST"
		connection.doOutput = true
		connection.setFixedLengthStreamingMode(request.size)
		connection.setRequestProperty("Content-Type", "application/json")
		connection.setRequestProperty("Authorization", "Bearer $token")
		if (!write(connection.outputStream)) return null
		connection.responseCode
	} finally {
		connection.disconnect()
	}
}
