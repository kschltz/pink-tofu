# Pink Tofu — Core Guidelines

Guiding principles for the case-based memory system. Prefer these over ad hoc design choices.

## 1. Encrypted at rest

All persisted case/memory data is stored **encrypted only**. Plaintext must not land on disk in the primary store.

- Encryption is a hard requirement of the storage layer, not an optional mode.
- Key material is never written into the store, git sync payloads, or MCP tool responses.
- Decryption happens only in memory for the duration of a request that needs plaintext.
- **Custody:** unlock with a **user passphrase**. Recovery is **Option A**: a one-time high-entropy recovery key shown as a **QR code** (plus human-readable fallback) at init and after rotate. Details: [KEY_CUSTODY.md](./KEY_CUSTODY.md).

## 2. Git holds all files

The knowledge/case vault is a **git-backed tree**. **Git holds all vault files** (ciphertext and accompanying non-secret metadata such as salts, wrapped-key blobs, ids, indexes that do not reveal plaintext). Sync to a remote git host (e.g. GitHub) is BYOK / user-owned — no vendor cloud lock-in.

- Remotes are user-controlled; credentials stay in the environment / git config, never in tool args.
- Everything that belongs in the vault is committed and syncable; there is no “local-only plaintext cases” path.
- Secrets that must never leave the machine: the **passphrase**, the **raw recovery secret** (if shown once / printed), and any **unwrapped DEK** in memory. Wrapped keys and ciphertext **do** live in git.

## 3. MCP is the interaction surface

Agents and clients talk to this system **only through an MCP server**.

- Tools are the public API: retrieve, retain, sync, inspect, prune, etc.
- No parallel “import this library and call internals” path for agent use.
- MCP tools return **minimal, on-demand context** (see §4), not whole dumps of the case bank.

## 4. Small case base, context on demand

Keep the case bank **small and curated**. Prefer fetching what the LLM needs **when it needs it**.

- Do not stuff large case banks or full histories into the context window by default.
- Retrieval returns a few high-utility neighbors (research default: **K ≈ 4**), not pages of near-duplicates.
- Selective retention: store successes and failures with outcomes; dedupe; prune by utility / time-decay.
- “More memory” means better retrieval and hygiene, not a fatter prompt.

## 5. Protocols for external I/O

Anything that depends on the network or an external process is isolated behind a **protocol**. Protocol implementations instrument inputs and outputs with **malli** schemas.

Applies to: git remotes, embedding/similarity backends (if any), key providers, MCP transport helpers, QR renderers that shell out, etc.

Protocols are also the **test seam**: end-to-end tests of major flows mock external services **through their protocols**, not by patching internals or hitting live remotes by default.

## 6. Case-based reasoning shape

Memory follows the CBR cycle: **Retrieve → Reuse → Revise → Retain**.

- Cases carry problem, solution/trajectory, and **outcome** (including failures).
- Adaptation (reuse/revise) is first-class; retrieval alone is not enough.
- CBR here is not vanilla RAG over static docs: the bank grows online from agent experience.

## 7. Implementation principles: DRY and YAGNI

- **DRY** — Don’t Repeat Yourself. Share one vault root, one crypto envelope, one protocol per external concern. Prefer extracting a function or protocol when the same logic would otherwise be copied across MCP tools, core, and tests.
- **YAGNI** — You Aren’t Gonna Need It. Build what the locked guidelines and current task require. Defer Shamir, OS keychain, auto-sync policies, and other “nice later” ideas until a real need appears. No speculative abstractions.

When DRY and YAGNI conflict, prefer **YAGNI first**, then dedupe once duplication is real (rule of three is a reasonable trigger).

## 8. Testing major flows

- **Major flows are tested end-to-end** (examples: vault init → unlock → retain → retrieve; recover → rotate passphrase + QR; sync against a git protocol fake).
- External services are **mocked at the protocol boundary** (see §5). Real network calls are opt-in, not the default CI path.
- Tests assert observable behavior through the public surface (MCP tools / core API), not private implementation details.
- Regressions: after code lands, re-run the relevant suite before considering the change done.

## 9. Agentic development workflow

All agentic (and human) development on this project follows this order. Do not skip ahead.

1. **Plan** the change (scope, files, invariants touched).
2. **Prototype** in a **Clojure REPL** — explore shapes, crypto, protocols, and data flow interactively.
3. **Verify** the prototype behaves as intended in the REPL.
4. **Write** the actual code (promote the proven shape into namespaces / MCP wiring).
5. **Add test cases** for the flow (E2E with protocol mocks where externals are involved).
6. **Verify regressions** (run the suite; fix what broke).
7. **Only then** move forward to the next change.

Shipping code without REPL proof and tests for a major flow is incomplete work.

---

When a design choice conflicts with these guidelines, change the design or explicitly amend this document.
