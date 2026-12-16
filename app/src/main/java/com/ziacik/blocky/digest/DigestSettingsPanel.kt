package com.ziacik.blocky.digest

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.content.SharedPreferences
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun DigestSettingsPanel(activity: Activity) {
	val context = LocalContext.current
	val settings = remember(context) { DigestSettings(context.applicationContext) }
	val preferences = settings.state
	var sender by rememberSaveable { mutableStateOf(preferences.getString("sender", null).orEmpty()) }
	var recipient by rememberSaveable { mutableStateOf(preferences.getString("recipient", null).orEmpty()) }
	var active by remember { mutableStateOf(preferences.getBoolean("active", false)) }
	var status by remember { mutableStateOf(preferences.getString("status", null)) }
	var limitedHistory by remember { mutableStateOf(preferences.contains("startDay")) }
	var lastSentAt by remember { mutableStateOf(preferences.getLong("lastSentAt", 0L)) }
	var lastSentCount by remember { mutableStateOf(preferences.getInt("lastSentCount", 0)) }
	var waitingForGoogle by rememberSaveable { mutableStateOf(false) }
	var busy by remember { mutableStateOf(false) }
	val scope = rememberCoroutineScope()
	var message by remember { mutableStateOf<String?>(null) }

	DisposableEffect(preferences) {
		val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
			active = preferences.getBoolean("active", false)
			status = preferences.getString("status", null)
			limitedHistory = preferences.contains("startDay")
			lastSentAt = preferences.getLong("lastSentAt", 0L)
			lastSentCount = preferences.getInt("lastSentCount", 0)
		}
		preferences.registerOnSharedPreferenceChangeListener(listener)
		onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
	}

	fun complete(result: AuthorizationResult?, requestedSender: String, requestedRecipient: String) {
		waitingForGoogle = false
		scope.launch {
			busy = true
			val saved = result?.digestToken() != null && withContext(Dispatchers.IO) {
				settings.enable(requestedSender, requestedRecipient)
			}
			busy = false
			message = if (saved) null else "Nepodarilo sa povoliť odosielanie cez Gmail."
		}
	}

	val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
		val authorization = if (result.resultCode == Activity.RESULT_OK) {
			try {
				Identity.getAuthorizationClient(activity).getAuthorizationResultFromIntent(result.data)
			} catch (_: ApiException) {
				null
			}
		} else null
		complete(authorization, sender.trim(), recipient.trim())
	}

	Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
		Text("DOTMAIL · DENNÝ CSV PREHĽAD")
		Text(if (active && limitedHistory) {
			"Bločky od dátumu zapnutia. Celú históriu môžeš zahrnúť nižšie."
		} else {
			"Prvý prehľad zahŕňa celú históriu bločkov. Ďalšie prehľady iba nové a zmenené bločky."
		})
		Text("Odosiela sa obchod, dátum, položky, kategórie a sumy. Najviac raz denne pri pripojení.")
		OutlinedTextField(sender, { sender = it }, Modifier.fillMaxWidth(), enabled = !active && !busy && !waitingForGoogle,
			singleLine = true, label = { Text("Google účet odosielateľa v tomto zariadení") })
		OutlinedTextField(recipient, { recipient = it }, Modifier.fillMaxWidth(), enabled = !active && !busy && !waitingForGoogle,
			singleLine = true, label = { Text("E-mail príjemcu") })
		when (status) {
			"uncertain" -> Text("Doručenie posledného prehľadu sa nedá potvrdiť. Prehľad znova neodošleme. Skontroluj Odoslané v Gmaile.")
			"auth" -> Text("Odosielanie je pozastavené. Obnov povolenie Gmailu.")
			"rejected" -> Text("Gmail prehľad odmietol. Skontroluj nastavenie účtu alebo adresu príjemcu.")
			else -> Text(if (active) "Odosielanie je zapnuté." else "Odosielanie je vypnuté.")
		}
		message?.let { Text(it) }
		if (!active || status != null) {
			Button(
				enabled = !busy && !waitingForGoogle && validDigestEmail(sender.trim()) && validDigestEmail(recipient.trim()),
				onClick = {
					busy = true
					message = null
					val requestedSender = sender.trim()
					val requestedRecipient = recipient.trim()
					Identity.getAuthorizationClient(activity).authorize(digestRequest(requestedSender))
						.addOnCompleteListener(activity) { task ->
							val result = if (task.isSuccessful) task.result else null
							val pending = result?.pendingIntent
							if (result?.hasResolution() == true && pending != null) {
								waitingForGoogle = true
								busy = false
								launcher.launch(IntentSenderRequest.Builder(pending).build())
							} else complete(result, requestedSender, requestedRecipient)
						}
				},
			) {
				Text(when {
					status == "uncertain" -> "Pokračovať bez opakovania prehľadu"
					active -> "Obnoviť povolenie Gmailu"
					else -> "Povoliť denné odosielanie"
				})
			}
		}
		if (active) {
			if (lastSentAt > 0L) {
				Text("Posledné úspešné odoslanie: ${DateFormat.getDateTimeInstance().format(Date(lastSentAt))} · počet bločkov: $lastSentCount")
			} else {
				Text("Zatiaľ bez zaznamenaného úspešného odoslania.")
			}
			if (limitedHistory) {
				Button(enabled = !busy && !waitingForGoogle && status == null, onClick = {
					scope.launch {
						busy = true
						val saved = withContext(Dispatchers.IO) {
							settings.includeHistory().also { if (it) settings.requestNow() }
						}
						busy = false
						message = if (saved) "Celá história je zahrnutá do ďalšieho prehľadu." else "Nepodarilo sa zahrnúť celú históriu."
					}
				}) { Text("Zahrnúť a odoslať celú históriu") }
			}
			Button(enabled = !busy && !waitingForGoogle && status == null, onClick = {
				scope.launch {
					busy = true
					val requested = withContext(Dispatchers.IO) { settings.requestNow() }
					busy = false
					message = if (requested) "Kontrola neodoslaných bločkov je naplánovaná." else "Odoslanie teraz nie je možné (denný limit alebo pozastavenie)."
				}
			}) { Text("Odoslať teraz") }
			Text("Vypnutie nezruší prehľad, ktorý sa už odosiela.")
			Button(enabled = !busy && !waitingForGoogle, onClick = {
				scope.launch {
					busy = true
					val saved = withContext(Dispatchers.IO) { settings.disable() }
					busy = false
					if (!saved) message = "Nepodarilo sa vypnúť odosielanie."
				}
			}) { Text("Vypnúť denné odosielanie") }
		}
	}
}
