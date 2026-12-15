# Bločky daily digest implementation plan

**Goal:** Opt-in daily Bločky CSV email.
**Architecture:** Compose settings bind a sender/recipient pair; a constrained periodic worker computes changed receipt fingerprints and writes a durable intent before POSTing.
**Stack:** Kotlin, WorkManager, Google AuthorizationClient, Gmail REST.
**Spec:** ../specs/2026-12-16-daily-digest.md

- [ ] Test CSV IDs/escaping, day gate, and filtering after confirmed delivery.
- [ ] Implement pure digest payload and identity functions.
- [ ] Wire Gmail scope, local opt-in, durable send guard, and Activity result callbacks.
- [ ] Run unit, lint, and debug build; exercise settings entry point when a device is available.
