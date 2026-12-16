package com.ziacik.blocky.digest

import com.ziacik.blocky.model.Receipt
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64

internal fun validDigestEmail(value: String): Boolean =
	value.length <= 254 && Regex("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9-]+(?:[.][A-Za-z0-9-]+)+").matches(value)

internal fun isDigestDue(today: LocalDate, lastSentDay: String?): Boolean =
	lastSentDay == null || today.isAfter(LocalDate.parse(lastSentDay))

internal fun digestStartInclusive(startDay: String?, zone: ZoneId): Long =
	startDay?.let { LocalDate.parse(it).atStartOfDay(zone).toInstant().toEpochMilli() } ?: Long.MIN_VALUE

private fun digestHash(value: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
	MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)),
)

internal data class DigestPayload(val csv: String, val fingerprints: Set<String>) {
	companion object {
		fun create(receipts: List<Receipt>, zone: ZoneId, known: Set<String>): DigestPayload {
			val fingerprints = mutableSetOf<String>()
			val csv = buildString {
				append("source,record_type,receipt_id,item_id,date,merchant,item,amount_eur_cents,category,subcategory\r\n")
				for (receipt in receipts.sortedWith(compareBy(Receipt::issuedAt, Receipt::id))) {
					val id = digestHash("blocky:" + receipt.id)
					val date = Instant.ofEpochMilli(receipt.issuedAt).atZone(zone).toLocalDate()
					val merchant = csvText(receipt.merchant)
					val rows = buildString {
						append("blocky,receipt,$id,,$date,$merchant,,${receipt.totalCents},,\r\n")
						receipt.items.forEachIndexed { index, item ->
							val itemId = digestHash("$id:$index")
							append("blocky,item,$id,$itemId,$date,$merchant,")
							append(csvText(item.canonicalName)).append(',').append(item.totalCents).append(',')
							append(csvText(item.category)).append(',').append(csvText(item.subcategory.orEmpty())).append("\r\n")
						}
					}
					val fingerprint = "$id:" + digestHash(rows)
					if (fingerprint !in known) {
						fingerprints.add(fingerprint)
						append(rows)
					}
				}
			}
			return DigestPayload(csv, fingerprints)
		}

		private fun csvText(value: String): String {
			val formula = value.firstOrNull() in listOf('\t', '\r', '\n') ||
				value.trimStart().firstOrNull() in listOf('=', '+', '-', '@', '＝', '＋', '－', '＠')
			val safe = if (formula) "'$value" else value
			return "\"" + safe.replace("\"", "\"\"") + "\""
		}
	}
}
