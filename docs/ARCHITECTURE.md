# Pink Tofu — Architecture

Plan-level architecture for the case-based memory tool. Aligns with [GUIDELINES.md](./GUIDELINES.md) and [KEY_CUSTODY.md](./KEY_CUSTODY.md).

## Big picture

MCP is the only agent-facing surface. Core stays in-process. Network and other external I/O cross a protocol boundary with malli-instrumented inputs/outputs. The vault is a user-owned git tree of ciphertext.

**Store vs Git:** both operate on the **same vault root**. Store owns layout and read/write; Git only versions and syncs that tree.

```mermaid
flowchart TB
  subgraph Clients["Agent / host clients"]
    Agent["LLM agent / IDE"]
  end

  subgraph MCP["Pink Tofu MCP server"]
    Tools["MCP tools\nretrieve · retain · unlock · recover · git_remote · sync · prune"]
    Core["CBR + vault core\n(in-process, no network)"]
    Tools --> Core
  end

  subgraph Protocols["Protocol boundary + malli I/O"]
    CryptoP["Crypto protocol\nArgon2id · wrap/unwrap · AEAD"]
    StoreP["Store protocol\nread/write vault tree"]
    GitP["Git protocol\ncommit · push · pull"]
    QRP["QR protocol\nencode recovery secret"]
  end

  subgraph Disk["User-owned vault repo (git)"]
    Cipher["Encrypted cases"]
    Wraps["Passphrase wrap + recovery wrap\nsalt · KDF params"]
    Meta["Non-secret indexes / ids"]
  end

  subgraph Remote["Remote git host e.g. GitHub"]
    Rem["Same ciphertext tree"]
  end

  Agent -->|"tool calls (minimal context)"| Tools
  Core --> CryptoP
  Core --> StoreP
  Core --> GitP
  Core --> QRP
  StoreP --> Cipher
  StoreP --> Wraps
  StoreP --> Meta
  GitP --> Disk
  GitP --> Rem
  QRP -.->|"one-shot display only\nNOT in git"| UserQR["User offline QR / print"]
```

## Trust and crypto flow

Passphrase path and recovery path are alternatives; both yield the same in-memory DEK. Plaintext exists only for the duration of a tool call. Wraps and salt live in the git vault; the QR does not.

```mermaid
flowchart LR
  PP["Passphrase"] --> KDF["Argon2id + salt"]
  KDF --> KEK["KEK"]
  KEK --> Unwrap1["Unwrap"]
  RK["Recovery key\nfrom QR scan / typed fallback"] --> Unwrap2["Unwrap"]
  Unwrap1 --> DEK["DEK in memory"]
  Unwrap2 --> DEK
  DEK --> AEAD["AEAD encrypt/decrypt"]
  AEAD --> Cases["Case plaintext\nonly while handling a tool call"]
```

## CBR sequence

Reuse/revise runs in the agent (LLM). Pink Tofu retrieves small case bundles and retains outcomes. `sync` is shown as an explicit step so network I/O stays intentional (auto-sync can be a later policy).

```mermaid
sequenceDiagram
  participant A as Agent
  participant M as MCP tools
  participant C as CBR core
  participant V as Encrypted vault
  participant G as Git remote

  Note over M: vault must be unlocked in-session

  A->>M: retrieve(problem, k≈4)
  M->>C: similarity / utility select
  C->>V: decrypt only chosen cases
  M-->>A: small case bundle + outcomes

  A->>A: reuse / revise (LLM)

  A->>M: retain(case, outcome)
  M->>C: selective retain (dedupe / utility)
  C->>V: encrypt + write
  A->>M: sync()
  M->>G: commit / push ciphertext tree
```

## Layering

| Layer | Responsibility | Network? |
|-------|----------------|----------|
| MCP tools | Public API; return small on-demand context | Transport only |
| CBR core | Retrieve / score / retain / prune | No |
| Crypto protocol | Passphrase, recovery, DEK, AEAD | No |
| Store protocol | Vault filesystem layout at one root | No |
| Git protocol | Version and sync that same root | Yes |
| QR protocol | Emit recovery QR at init/recover | No (local render) |

## Development and testing

See [GUIDELINES.md](./GUIDELINES.md) §§7–9: DRY / YAGNI, E2E tests with protocol mocks, and the plan → Clojure REPL prototype → verify → code → tests → regressions workflow.

## Invariants

1. MCP is the only agent door — no dumping the whole case bank into context.
2. Git holds the whole vault — ciphertext + wraps + non-secret meta; never passphrase / raw recovery / DEK / QR.
3. Decrypt on demand — only chosen cases (and the active retain write) touch plaintext.
4. External I/O behind protocols + malli.
5. Recovery is Option A + QR; rotate kit after every recover.
