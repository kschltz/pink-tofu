# Case-Based Memory for Agentic Use — Research Notes

Research snapshot for Pink Tofu. Informs design; does not override [GUIDELINES.md](./GUIDELINES.md).

## What CBR means for agents

Classic cycle: **Retrieve → Reuse → Revise → Retain**.

Cases are experiential tuples (problem / solution / outcome), not static RAG documents. Agents improve by growing a case bank without fine-tuning the LLM.

CBR ≠ vanilla RAG: cases grow online, carry outcomes, and support continual learning without weight updates.

## Systems surveyed

| System | Contribution |
|--------|----------------|
| **Memento** (+ Memento 2 / SRDP) | Memory-augmented MDP; planner–executor; Read = policy improvement, Write = policy evaluation. Non-parametric vs parametric case selection. **K ≈ 4** often best. Store successes and failures. |
| **OBAM** | Online boundary-aware memory: contrasting cases near decision boundaries → discriminative rules when similar cases conflict. |
| **A-Mem** | Zettelkasten-style agentic memory: note construction, link generation, memory evolution. Strong multi-hop conversational memory. |
| **APEX-EM** | Structured procedural–episodic traces; hybrid retrieval (semantic + structural + plan DAG). Large gains from plan reuse. |
| **ExpRAG** | Full trajectories as in-context experience; retrieval during training helps OOD generalization. |
| **MemoBankRL** | Case-bank hygiene: similarity dedup (~0.85), negative-case validation, time-decay utility pruning (~47% size cut, better positive retrieval). |

Survey: Hatalis et al., CBR for LLM agents (`arXiv:2504.06943`) — case form `(P, S, O, M)`, hybrid retrieval, selective retention (novelty / effectiveness / generalizability).

Also noted: CBR-RAG, DS-Agent, AriGraph (semantic + episodic KG), transferable real-world case learning, Watson’s case-based persistent memory for LLMs.

## Design principles from the literature

1. Prefer **small, curated** case banks over large noisy ones (avoid “swamping”).
2. Store **both success and failure** trajectories.
3. Hard part is **adaptation** (generative revise/reuse), not just retrieval.
4. **Maintenance matters**: dedup, utility scoring, pruning, quality gates on negatives.
5. Online growth without weight updates is the point of non-parametric case memory.

## Alignment with Pink Tofu guidelines

| Research finding | Guideline fit |
|------------------|---------------|
| Small K, curated bank | §4 Small case base, context on demand |
| Outcomes including failures | §6 CBR shape |
| Selective retention / pruning | §4 |
| Agent-facing tools, not dump-everything | §3 MCP + §4 on-demand |
| Continual learning via store | Encrypted store (§1) + optional git sync (§2) |

## Pointers

- Memento: `arXiv:2508.16153` — GitHub Agent-on-the-Fly/Memento
- Memento 2 / SRDP: `arXiv:2512.22716`
- CBR survey: `arXiv:2504.06943`


## Pink Tofu v1 correlation (locked)

- **BM25** on problem text, **K = 4**, return outcomes.
- Next: outcome re-rank + retain dedupe (~0.85).
- Later optional: embeddings behind a protocol (hybrid shortlist).
