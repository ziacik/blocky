package com.ziacik.blocky.digest

import com.ziacik.blocky.model.Receipt
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class DigestPayloadTest {
	@Test fun csvProtectsFormulasAndNeverIncludesOriginalIdOrRawReceipt() {
		val receipt = Receipt("secret-original-id", "  =1,\"č\"", 0, -123, emptyList(), "secret-raw")
		val digest = DigestPayload.create(listOf(receipt), ZoneOffset.UTC, emptySet())
		assertTrue(digest.csv.contains("\"'  =1,\"\"č\"\"\""))
		assertTrue(digest.csv.contains("1970-01-01"))
		assertTrue(digest.csv.contains(",-123,"))
		assertFalse(digest.csv.contains("secret"))
		assertTrue(DigestPayload.create(listOf(receipt), ZoneOffset.UTC, digest.fingerprints).fingerprints.isEmpty())
		assertTrue(DigestPayload.create(listOf(receipt.copy(totalCents = 42)), ZoneOffset.UTC, digest.fingerprints).fingerprints.isNotEmpty())
	}
	@Test fun noSecondSendOnSameOrEarlierLocalDate() {
		assertFalse(isDigestDue(LocalDate.parse("2026-12-16"), "2026-12-16"))
		assertFalse(isDigestDue(LocalDate.parse("2026-12-15"), "2026-12-16"))
		assertTrue(isDigestDue(LocalDate.parse("2026-12-17"), "2026-12-16"))
	}
	@Test fun fullHistoryHasNoLowerDateBoundAndLegacySelectionIsPreserved() {
		assertEquals(Long.MIN_VALUE, digestStartInclusive(null, ZoneOffset.UTC))
		assertEquals(0L, digestStartInclusive("1970-01-01", ZoneOffset.UTC))
	}
	@Test fun expandingHistoryDoesNotResendAlreadyExportedReceipts() {
		val old = Receipt("old", "Old shop", 0, 100, emptyList(), "")
		val recent = Receipt("recent", "Recent shop", 86400000, 200, emptyList(), "")
		val known = DigestPayload.create(listOf(recent), ZoneOffset.UTC, emptySet()).fingerprints
		val backfill = DigestPayload.create(listOf(old, recent), ZoneOffset.UTC, known)
		assertEquals(1, backfill.fingerprints.size)
		assertTrue(backfill.csv.contains("Old shop"))
		assertFalse(backfill.csv.contains("Recent shop"))
	}
	@Test fun rejectsAddressHeaderInjection() {
		assertFalse(validDigestEmail("a@example.com\r\nBcc: other@example.com"))
		assertTrue(validDigestEmail("a+digest@example.com"))
	}
}
