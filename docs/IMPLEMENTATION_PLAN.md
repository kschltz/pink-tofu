# Pink Tofu — Implementation Plan

Goal: ship the locked architecture in **smallest valuable tasks**. Each task must leave something demonstrable (REPL proof and/or a test). Follow [GUIDELINES.md](./GUIDELINES.md) §§7–9: DRY/YAGNI, protocol mocks, plan → REPL → verify → code → tests → regressions → next.

Related: [ARCHITECTURE.md](./ARCHITECTURE.md), [KEY_CUSTODY.md](./KEY_CUSTODY.md), [RESEARCH.md](./RESEARCH.md).

## Locked: case correlation (v1 ladder)

Decided 2026-07-21:

1. **T19 (v1):** **BM25** over case problem text; default **K = 4**; return ≤K neighbors **with outcomes**. No embeddings.
2. **T19b (soon after):** outcome-aware re-rank + retain-time dedupe (~0.85 similarity).
3. **T19c (optional later):** embedding similarity **behind a protocol** only if lexical proves insufficient.

Do not dump large result sets into context.

## Rules for slicing

- One task = one concern. Prefer a thin vertical slice over a large horizontal layer.
- Every task has an **acceptance** line. If it cannot be verified in a Clojure REPL and/or a test, it is too vague — split it.
- No speculative features (Shamir, OS keychain, auto-sync, embeddings-as-required).
- Mock externals **only** via protocols.
- Do not start task N+1 until N’s tests/REPL acceptance pass.

## Dependency overview

```mermaid
flowchart TB
  P0[P0 Skeleton]
  P1[P1 Malli + protocols shell]
  P2[P2 Crypto AEAD]
  P3[P3 KDF + wrap]
  P4[P4 Keybag store]
  P5[P5 Session unlock]
  P6[P6 Recovery + QR]
  P7[P7 Vault init/recover]
  P8[P8 Case blob store]
  P9[P9 Retain / retrieve]
  P10[P10 Git sync protocol]
  P11[P11 MCP tools]
  P12[P12 E2E major flows]

  P0 --> P1 --> P2 --> P3 --> P4 --> P5 --> P6 --> P7
  P4 --> P8 --> P9
  P5 --> P9
  P7 --> P9
  P9 --> P10 --> P11 --> P12
  P7 --> P11
```

---

## P0 — Project skeleton

### T01 — deps and REPL entry
- **Do:** `deps.edn` with Clojure + test runner deps only (add libs when a task needs them). Minimal `src/` + `test/` + `dev/user.clj` REPL helpers.
- **Accept:** `clj -M:dev` (or equivalent) starts; `(require 'user)` works.
- **Value:** every later task has a REPL.

### T02 — doc index in README
- **Do:** Short README pointing at `docs/*` and stating the §9 workflow.
- **Accept:** Newcomer can find guidelines + this plan from repo root.
- **Value:** agents and humans share one entry point.

---

## P1 — Malli + protocol shells

### T03 — malli instrumentation helper
- **Do:** Tiny helper to instrument a fn with `:input` / `:output` schemas (dev/test on).
- **Accept:** Instrumented fn rejects bad input in REPL; good input returns.
- **Value:** standard for all protocol impls.

### T04 — protocol namespaces (no behavior)
- **Do:** Empty/stub protocols: `Crypto`, `Store`, `Git`, `QR` with docstrings matching architecture.
- **Accept:** REPL can resolve protocol vars; no implementations required yet.
- **Value:** names and boundaries locked before code spreads.

---

## P2 — Crypto AEAD

### T05 — AEAD roundtrip (crypto protocol + one impl)
- **Do:** Encrypt/decrypt bytes with a raw key (XChaCha20-Poly1305 or AES-GCM — pick one in this task). Malli on inputs/outputs.
- **Accept:** REPL roundtrip; unit test tamper → fail.
- **Value:** first real secret-handling code.

---

## P3 — KDF + envelope wraps

### T06 — Argon2id passphrase → KEK
- **Do:** Derive KEK from passphrase + salt; persistable salt params schema.
- **Accept:** Same inputs → same KEK; test asserts length/stability.
- **Value:** passphrase path started.

### T07 — Wrap / unwrap DEK
- **Do:** Generate DEK; `wrap(KEK, DEK)` / `unwrap`; malli schemas.
- **Accept:** REPL wrap→unwrap identity; wrong KEK fails closed.
- **Value:** envelope encryption core.

---

## P4 — Keybag on store protocol

### T08 — Store protocol + filesystem impl (vault root only)
- **Do:** Read/write opaque bytes at relative paths under a vault root. No git.
- **Accept:** REPL write/read file under temp dir; test cleanup.
- **Value:** single vault root seam (Store owns layout).

### T09 — Keybag layout + save/load
- **Do:** Fixed relative paths for salt, KDF params, passphrase-wrap, recovery-wrap. Save/load via Store.
- **Accept:** Roundtrip keybag in temp vault; no plaintext DEK on disk (assert file bytes ≠ DEK).
- **Value:** git-ready ciphertext key material without git yet.

---

## P5 — Session unlock

### T10 — In-memory session (lock / unlock with passphrase)
- **Do:** Unlock: load keybag → KDF → unwrap DEK → hold DEK in session atom. Lock clears DEK.
- **Accept:** REPL unlock/lock; test locked session cannot decrypt.
- **Value:** “vault must be unlocked in-session” becomes real.

---

## P6 — Recovery + QR

### T11 — Recovery key generate + recovery wrap
- **Do:** Generate high-entropy recovery secret; wrap DEK; unwrap via recovery path into session.
- **Accept:** REPL unlock via recovery secret; unit test.
- **Value:** second unlock path.

### T12 — QR protocol + impl (encode secret → QR payload/image bytes)
- **Do:** Encode versioned recovery string into QR (error correction Q/H). Human-readable fallback string returned alongside. **Do not** write QR into vault store.
- **Accept:** REPL produces QR bytes + fallback; test payload roundtrip decode if we add a decoder helper, or golden-size smoke check.
- **Value:** locked Option A delivery mechanism.

---

## P7 — Vault init / recover flows

### T13 — `vault-init!` (compose keybag + session + QR one-shot)
- **Do:** Create vault root, DEK, wraps, save keybag, return QR + fallback once; require ack flag before marking ready if we gate that.
- **Accept:** REPL init on temp dir; keybag present; DEK not on disk; QR not under vault root.
- **Value:** first user-facing custody flow.

### T14 — `vault-recover!` (rotate passphrase + recovery + new QR)
- **Do:** Unlock via recovery → set new passphrase wraps → new recovery secret → new QR; old recovery wrap invalid.
- **Accept:** Test old recovery fails after rotate; new passphrase unlocks.
- **Value:** locked rotate-after-recover policy.

---

## P8 — Case blobs

### T15 — Case malli schema
- **Do:** Schema for case: id, problem, solution/trajectory, outcome, metadata timestamps. Keep minimal.
- **Accept:** Valid/invalid examples in tests.
- **Value:** shared language for retain/retrieve.

### T16 — Encrypt case ↔ store blob
- **Do:** Given session DEK, encode case → AEAD blob → Store path by id. Load/decrypt one case.
- **Accept:** REPL retain-shaped write/read; tamper test.
- **Value:** encrypted cases at rest.

---

## P9 — Retain / retrieve (CBR minimum)

### T17 — `retain!` (always-keep v1)
- **Do:** Validate case → encrypt → store. YAGNI: no dedupe/utility yet (comes in T19b).
- **Accept:** Test retain then load by id.
- **Value:** write path of CBR.

### T18 — `retrieve-by-id`
- **Do:** Decrypt single case if unlocked.
- **Accept:** Test hit/miss.
- **Value:** smallest retrieve.

### T19 — `retrieve` top-K via BM25 (locked v1)
- **Do:** Rank cases with **BM25** on problem text. Default **K = 4**. Return ordered neighbors including **outcomes** (success and failure). Deterministic; no network; no embeddings.
- **Accept:** Fixture cases; retrieve returns ≤K ordered neighbors with outcomes; unit tests prove BM25 ordering on fixtures; no network.
- **Value:** on-demand small context without bloat; matches July 2026 “small curated K” consensus.

### T19b — Outcome re-rank + retain dedupe
- **Do:** After BM25, re-rank using outcomes (boost useful successes; keep a close failure when scores tie closely). On `retain!`, dedupe/merge when similarity ≥ ~0.85.
- **Accept:** Tests show re-rank changes order given same BM25 ties; near-duplicate retain is rejected or merged.
- **Value:** CBR-native hygiene without embeddings.

### T19c — Embedding similarity protocol (optional)
- **Do:** Only if T19/T19b prove insufficient on paraphrase. Similarity behind a **protocol** with malli I/O; mock in tests; hybrid with BM25 shortlist.
- **Accept:** Protocol fake drives retrieve in tests; real impl optional/local.
- **Value:** semantic paraphrase without baking a vendor into core.

---

## P10 — Git sync (protocol first)

### T20 — Git protocol + fake impl
- **Do:** Protocol ops: status/add/commit/push/pull (minimal set). Fake records calls in memory for tests.
- **Accept:** Unit test fake records commit of vault paths.
- **Value:** test seam before real git.

### T21 — `sync!` via Git protocol
- **Do:** Core sync calls protocol against vault root (add ciphertext tree → commit → optional push). Wire real git impl thin; default tests use fake.
- **Accept:** E2E-ish test with fake: retain → sync → fake saw commit.
- **Value:** architecture sync step without needing GitHub.

### T22 — Real git impl (local repo only)
- **Do:** Protocol impl using local git (push optional / noop unless remote configured). Still no network in CI.
- **Accept:** Temp git repo commit after sync; test asserts commit exists.
- **Value:** “git holds all files” locally true.

### T22b — Real remotes (GitHub default, user-configurable)
- **Do:** LocalGit push/pull talk to configured remotes. URL resolver: full URL/path/scp pass through; `owner/repo` expands to `https://{host}/owner/repo.git` with default host `github.com`. Env: `PINK_TOFU_GIT_HOST`, `PINK_TOFU_GIT_REMOTE` (name, default `origin`), `PINK_TOFU_GIT_REMOTE_URL`. MCP `git_remote` configures remotes; credentials never in tool args. CI uses local bare repos (no network).
- **Accept:** Tests: shorthand→GitHub URL; custom host; push/pull via bare remote; MCP `git_remote` + `sync` with `push:true`.
- **Value:** BYOK sync to GitHub or any git host without vendor lock-in.

---

## P11 — MCP surface

### T23 — MCP server skeleton + `ping`
- **Do:** MCP process exposes one health tool.
- **Accept:** Manual or automated call returns ok.
- **Value:** interaction surface exists.

### T24 — MCP `vault_init` / `vault_unlock` / `vault_lock`
- **Do:** Thin tools over core; never echo secrets after one-shot init display policy.
- **Accept:** Integration test or scripted MCP client against temp vault.
- **Value:** custody via MCP.

### T25 — MCP `retain` / `retrieve`
- **Do:** Tools return minimal bundles only.
- **Accept:** Scripted flow unlock → retain → retrieve K.
- **Value:** agent CBR path.

### T26 — MCP `vault_recover` / `sync`
- **Do:** Recover returns new QR once; sync uses git protocol.
- **Accept:** Tests with QR protocol + git fake.
- **Value:** full MCP happy path.

---

## P12 — Major-flow E2E hardening

### T27 — E2E: init → unlock → retain → retrieve → sync
- **Do:** One test namespace; Store real-temp, Git fake, QR capture-in-memory.
- **Accept:** Green in CI; no network.
- **Value:** guideline §8 satisfied for primary flow.

### T28 — E2E: recover → rotate → old kit dead → new unlock
- **Do:** Protocol mocks as above.
- **Accept:** Green in CI.
- **Value:** custody flow guarded.

---

## Explicitly later (not in this plan)

- Shamir shares, OS keychain, auto-sync, MCP `prune` tool, graph/Zettelkasten linking, LLM-as-reranker on every retrieve.
- Embedding backends only via **T19c** when justified.
- Add further tiny tasks only when needed (YAGNI).

## How to execute with the worker

- Assign **one task id** at a time (e.g. T01).
- Worker follows §9 workflow and reports: files touched, REPL proof, tests run.
- Captain reviews acceptance before sending the next id.

## Suggested first week order

Start: **T01 → T02 → T03 → T04 → T05 → T06 → T07 → T08 → T09 → T10**, then custody (T11–T14), then cases (T15–T19 → T19b), then git/MCP/E2E. T19c only if needed.
