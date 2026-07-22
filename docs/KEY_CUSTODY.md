# Key Custody — Passphrase + Recovery

**Decided:** unlock with a **passphrase**; recover via **Option A — one-time recovery key**, delivered as a **QR code** (and a scannable/printable emergency representation). Git holds **all vault files**, including ciphertext and wrapped-key material — never the passphrase or an unwrapped key.

## Envelope encryption (locked)

1. Generate a random **DEK** (data encryption key), e.g. 256-bit.
2. Encrypt all case/knowledge payloads with the DEK (AEAD, e.g. XChaCha20-Poly1305 or AES-256-GCM).
3. Derive a **KEK** from the user passphrase via **Argon2id**, with per-vault salt stored in git.
4. Store `wrap(KEK, DEK)` in git (passphrase-wrapped DEK).
5. Store `wrap(RecoveryKey, DEK)` in git (recovery-wrapped DEK).

```
                    ┌─────────────┐
   passphrase ──►   │ Argon2id    │──► KEK ──► unwrap ──┐
                    │ + salt      │                     │
                    └─────────────┘                     ▼
                                                   ┌─────────┐
   recovery   ──►   unwrap RecoveryWrap ──────────►│   DEK   │──► decrypt cases
   secret                                          └─────────┘
                                                         ▲
   (git)  passphrase-wrap(DEK)  recovery-wrap(DEK) ──────┘
```

- Passphrase change / recovery = **re-wrap the DEK only** (no full vault re-encrypt).
- Lost passphrase **and** recovery material ⇒ permanent loss (no backdoor).

## What may live in git

| In git (ok) | Never in git |
|-------------|--------------|
| Encrypted case blobs | Passphrase |
| Argon2id salt, KDF params | Raw recovery secret |
| Passphrase-wrapped DEK | Unwrapped DEK |
| Recovery-wrapped DEK | Plaintext cases |
| Non-secret indexes / ids / timestamps | QR image of the recovery secret (do not commit the QR) |

The QR encodes the recovery secret for offline storage. It is **shown/exported at init (and after rotate)** — it is **not** written into the git vault.

## Option A — Recovery key + QR (locked)

### Behavior

1. **`vault_init`**
   - User sets passphrase.
   - System generates DEK + high-entropy recovery secret.
   - System wraps DEK under passphrase KEK and under recovery key.
   - System **generates a QR code** encoding the recovery secret (and shows a human-readable fallback, e.g. mnemonic or grouped base32, so paper backup works without a camera).
   - User must acknowledge they saved/scanned the QR before the vault is marked ready.
2. **Normal unlock** — passphrase only.
3. **`vault_recover`**
   - User supplies recovery secret (scan QR or type fallback).
   - System unwraps DEK, **forces a new passphrase**, **rotates** recovery secret, generates a **new QR**, invalidates the old recovery wrap.
4. MCP tools never return passphrase, recovery secret, DEK, or QR payload in ordinary tool results after the one-shot init/recover display.

### QR specifics (design constraints)

- QR payload = the recovery secret (or a versioned envelope like `pink-tofu-recovery:v1:<secret>` so future scanners can detect format).
- Error-correction level high enough for print/photo (prefer **Q** or **H**).
- Keep payload short enough for reliable QR density (favor compact encoding; if using BIP39 words, QR can encode the entropy bytes or the word string — pick one canonical form and document it).
- Offer save-to-file / print path via MCP or CLI companion; do not auto-commit QR PNGs into the vault repo.
- After display, prefer wiping in-memory copies promptly.

### Rotate policy (locked)

After every successful recover: **new passphrase + new recovery secret + new QR**. Old emergency kits stop working.

### Deferred (not v1 requirements)

- Shamir N-of-M packaging of the same recovery secret.
- OS keychain session cache (convenience only — not recovery).
- Secondary passphrase as an alternate unlock.

## Threat model (brief)

- Remote git compromise → ciphertext + wraps only; Argon2id slows passphrase guessing; recovery key stays high-entropy.
- Attacker with git **and** a photo of the QR ≡ full access (treat QR like the passphrase).
- MCP must not leak secrets in logs or tool responses.

## Related

- [GUIDELINES.md](./GUIDELINES.md) §1–§2
- Alternatives considered (Shamir, secondary passphrase, keychain): see git history of this file / research notes if needed; **A + QR is the committed path**.
