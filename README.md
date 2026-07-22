# Pink Tofu

A case-based memory system for agentic workflows.

## Documentation

Start here:

- [GUIDELINES.md](docs/GUIDELINES.md) — Core principles (encrypted-at-rest, git-backed vault, MCP-only, small case base, protocols, CBR cycle)
- [ARCHITECTURE.md](docs/ARCHITECTURE.md) — Big picture, crypto flow, CBR sequence, layering
- [KEY_CUSTODY.md](docs/KEY_CUSTODY.md) — Passphrase unlock + recovery mechanism
- [IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md) — Task-by-task implementation plan (T01–T28)
- [RESEARCH.md](docs/RESEARCH.md) — Case-based reasoning research summary

## Development

**REPL:**
```bash
clj -M:dev
(require 'user)
(user/welcome)
```

**Tests:**
```bash
clj -M:test
```

**MCP server (stdio):**
```bash
clj -M:mcp
```
The server speaks JSON-RPC over stdio using the
[unravel-team/mcp-clojure-sdk](https://github.com/unravel-team/mcp-clojure-sdk).

Tools: `ping`, `vault_init`, `vault_open`, `vault_unlock`, `vault_lock`, `retain`,
`retrieve`, `vault_recover`, `git_remote`, `sync`.

After an MCP process restart, call `vault_unlock` with the passphrase (root from
`PINK_TOFU_VAULT` or an explicit `root` arg), or `vault_open` then `vault_unlock`.

**Git remotes (BYOK):** `vault_init` / `vault_open` bind LocalGit on the vault root.
Configure a remote with `git_remote` (`url` = full URL, path, or `owner/repo`
shorthand). Default host for shorthand is GitHub (`github.com`); override with
`host` or `PINK_TOFU_GIT_HOST` (e.g. GitLab / self-hosted). Then `sync` with
`push: true` or `remote: "origin"`. Credentials stay in git/SSH/env — never in
tool args. Optional env: `PINK_TOFU_GIT_REMOTE` (name, default `origin`),
`PINK_TOFU_GIT_REMOTE_URL` (auto-configured on init/open).

**Docker (MCP stdio):**
```bash
# requires a running Docker daemon (e.g. Colima / Docker Desktop)
docker build -t pink-tofu:local .
docker run --rm -i -v pink-tofu-vault:/vault pink-tofu:local

# or via compose + wrapper for MCP hosts:
docker compose build
./scripts/mcp-docker.sh
```
Vault data persists in the `pink-tofu-vault` Docker volume at `/vault` inside the container.
Pass `-i` (interactive) so the MCP client can speak on stdin/stdout. No published TCP port.
Use `vault_init` with `root` = `/vault` (or a subdir) so keybag/cases land on the volume.

## Workflow

Follow the agentic development workflow (see [GUIDELINES.md §9](docs/GUIDELINES.md#9-agentic-development-workflow)):

1. **Plan** the change
2. **Prototype** in Clojure REPL
3. **Verify** the prototype behaves as intended
4. **Write** the actual code
5. **Add tests** for the flow
6. **Verify regressions** (run the suite)
7. **Only then** move to the next task
