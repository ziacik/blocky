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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.content.SharedPreferences
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException

@Composable
internal fun DigestSettingsPanel(activity: Activity) {
	val context = LocalContext.current
	val settings = remember(context) { DigestSettings(context.applicationContext) }
	val preferences = settings.state
	var sender by rememberSaveable { mutableStateOf(preferences.getString("sender", null).orEmpty()) }
	var recipient by rememberSaveable { mutableStateOf(preferences.getString("recipient", null).orEmpty()) }
	var active by remember { mutableStateOf(preferences.getBoolean("active", false)) }
	var status by remember { mutableStateOf(preferences.getString("status", null)) }
	var busy by rememberSaveable { mutableStateOf(false) }
	var message by remember { mutableStateOf<String?>(null) }

	DisposableEffect(preferences) {
		val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
			active = preferences.getBoolean("active", false)
			status = preferences.getString("status", null)
		}
		preferences.registerOnSharedPreferenceChangeListener(listener)
		onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
	}

	fun complete(result: AuthorizationResult?) {
		busy = false
		message = if (result?.digestToken() != null && settings.enable(sender.trim(), recipient.trim())) {
			null
		} else {
			"Nepodarilo sa povoliť odosielanie cez Gmail."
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
		complete(authorization)
	}

	Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
		Text("DOTMAIL · DENNÝ CSV PREHĽAD")
		Text("Bločky od dnešného dňa: obchod, dátum, položky, kategórie a sumy. Raz denne pri pripojení, iba pri zmenách.")
		OutlinedTextField(sender, { sender = it }, Modifier.fillMaxWidth(), enabled = !active && !busy,
			singleLine = true, label = { Text("Google účet odosielateľa v tomto zariadení") })
		OutlinedTextField(recipient, { recipient = it }, Modifier.fillMaxWidth(), enabled = !active && !busy,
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
				enabled = !busy && validDigestEmail(sender.trim()) && validDigestEmail(recipient.trim()),
				onClick = {
					busy = true
					message = null
					Identity.getAuthorizationClient(activity).authorize(digestRequest(sender.trim()))
						.addOnCompleteListener(activity) { task ->
							val result = if (task.isSuccessful) task.result else null
							val pending = result?.pendingIntent
							if (result?.hasResolution() == true && pending != null) {
								launcher.launch(IntentSenderRequest.Builder(pending).build())
							} else complete(result)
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
			Button(enabled = !busy, onClick = {
				if (!settings.disable()) message = "Nepodarilo sa vypnúť odosielanie."
			}) { Text("Vypnúť denné odosielanie") }
		}
	}
}
