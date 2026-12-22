# Repository knowledge graph (Graphify)

Graphify builds a local graph of the code so that engineers and agents can find files and relationships
without reading large parts of the repository. It is an optional development tool. It is not a runtime
dependency, a quality gate or an architecture authority, and all work must remain possible without it.

## Authority

1. Accepted ADRs, the constitution, approved specifications and contracts define intended behavior.
2. Source code, tests, migrations and build configuration are the implementation evidence.
3. The graph is derived navigation data. It only says where to look.

Verify every material finding in the cited source file or ADR and cite that path, not the graph. An edge,
including one marked `EXTRACTED`, is not proof of a dependency, a financial invariant, a recovery
guarantee or an architecture rule. `INFERRED` edges are hypotheses. A missing edge or an empty result is
not proof that no relationship exists. The graph never changes business rules or architecture decisions.

## Prerequisites

- Git, and a POSIX `sh` (Git for Windows provides one).
- Optionally, the Graphify CLI on `PATH`. Tested with 0.9.119 (`uv tool install graphifyy==0.9.119`).
  No script installs or upgrades it. `GRAPHIFY_BIN` points to an executable that is not on `PATH`.

## Commands

| Task | Linux / Git Bash | Windows PowerShell |
|---|---|---|
| Is the graph current? | `sh scripts/graphify.sh status` | `pwsh scripts/graphify.ps1 status` |
| Incremental refresh | `sh scripts/graphify.sh update` | `pwsh scripts/graphify.ps1 update` |
| Full rebuild | `sh scripts/graphify.sh rebuild` | `pwsh scripts/graphify.ps1 rebuild` |
| Ask the graph | `sh scripts/graphify.sh query "..."` | `pwsh scripts/graphify.ps1 query "..."` |

Exit codes: 0 fresh or refreshed; 1 refresh failed (previous graph restored); 2 usage or environment;
3 another refresh is running; 10 stale; 11 graph or Graphify absent; 12 graph invalid or contaminated. The
query commands return Graphify's own code (3 ambiguous name, 4 no match), or 2, 11 or 12 from the script.

Use `update` for ordinary code changes. Use `rebuild` after a large refactor, a change to
`.graphifyignore` or `.graphifyrc`, a Graphify upgrade, when `update` refuses a smaller graph, or when the
graph or cache is invalid. An incremental result can differ slightly from a full rebuild. `rebuild` also
discards the saved build settings, community labels, AST cache and any semantic layer of this graph. A
failed rebuild restores them. Run one refresh at a time.

The graph, its cache and its freshness record live in `graphify-out/ebenyra-code-graph/`. `graphify-out/` is
ignored by Git and excluded from container build contexts. Refresh is always explicit:
no Git hook, watcher or gate runs it. The local quality gate runs only `tests/graphify/run.sh`, which tests
`scripts/graphify.sh` against a stub and neither needs nor starts Graphify.

## Freshness

A successful refresh records, in `.ebenyra-graph.env` beside the graph, the commit, branch, a fingerprint of
uncommitted and untracked content, the extraction scope, the Graphify version and the hash of the graph.
`status` reports `STALE` when any of them differs, and also when the graph was produced by running
`graphify` directly or its saved build settings widen the scope (`--no-gitignore`, `--exclude`). A failed
or interrupted refresh leaves no matching record. A graph built from a
modified worktree is reported with a note. `graphify check-update` only concerns pending semantic
extraction and says nothing about code freshness.

## Queries

Run `status` first. Keep output bounded. Ask through the script: it reads the maintained graph, keeps
providers and the query log disabled, and rejects `--graph`. A stale graph still answers, with a warning on
stderr and no change to the exit code; an absent or invalid graph is refused. Give seeds as repository-relative
paths or names: `affected` does not resolve absolute paths. A plain `graphify query` reads
`graphify-out/graph.json`, which this integration does not maintain.

```sh
sh scripts/graphify.sh query "<question>" --budget 2000 --depth 2
sh scripts/graphify.sh explain "<node>"
sh scripts/graphify.sh path "<source>" "<target>"     # add --undirected for shared dependencies
sh scripts/graphify.sh affected "<node>" --depth 2 | head -n 60
sh scripts/graphify.sh god-nodes --top 15
```

- Exit code 3 means the name is ambiguous: retry with a full node id from the list. Exit code 4 means no
  node matched: fall back to repository search.
- `affected` has no token budget. On a shared type it can print more than 60 KB.
- A `query` reports how many nodes it cut. A truncated answer is partial.
- Do not load `graph.json` or `GRAPH_REPORT.md` into an agent context by default.

## Agents and fallback

The main session, or `backend-implementer`, runs the commands and passes short excerpts to read-only
agents. Read-only agents keep `Read, Grep, Glob`. When the graph is absent, stale, ambiguous, incomplete
or contradicts the source, use normal repository search. For wallet, ledger, transactions, settlement,
recovery, fencing and security code, read the source directly whatever the graph says.

## Extraction scope

`.graphifyignore` allows only `services/`, `common/`, `infrastructure/`, `tests/`, `deploy/`, `scripts/`, `config/`, `docs/`,
`specs/`, `.specify/`, `pom.xml`, `compose.yaml`, `CLAUDE.md`, `README.md` and `SECURITY.md`, and then
excludes environment files, key and certificate files, secret directories, dumps, logs, build output,
binary documents and external reference material. `.gitignore` also applies, and Graphify has its own
list of sensitive file names.

These are scope rules, not a secret scanner: a credential written into an allowed source or configuration
file would be read like any other line. Secret scanning remains the job of the local quality gate.

Graphify always scans `memory/` inside its output directory and reads the learned-lessons overlay next to
`graph.json`, whatever the ignore rules say. The script therefore uses its own output directory,
`graphify-out/ebenyra-code-graph/`, so saved answers, corrections and reflections in `graphify-out/memory/`
and `graphify-out/reflections/` are never indexed or merged into answers. Do not run `graphify save-result`
or `graphify reflect` against that directory: the script refuses to run while `memory/`, `reflections/` or
`.graphify_learning.json` is inside it, and leaves them for you to move.

A checkout that used an earlier form of this script has unmaintained `graph.json`, `.ebenyra-*` and `cache`
entries directly in `graphify-out/`. They can be deleted; keep `memory/` and `reflections/`.

When you change the scope, test it in a throwaway repository with synthetic files, never with real
secrets.

## Semantic extraction and providers

The scripts run local AST extraction only, with `GRAPHIFY_BACKEND=none`, which disables every provider. Documents (ADRs, specifications, `docs/`) are therefore **not
in the graph**: read them directly, starting from [the ADR index](../adr/README.md).

Semantic extraction sends file content to a model provider. It is disabled by default. Running it requires
the owner to approve, in writing, the environment, the provider, the model and the files, and then to run
it by hand with an explicit `--backend`. Never let a provider be selected from API keys in the
environment (API keys, or AWS, Azure or Ollama settings): `graphify extract` without `--code-only` or with
`--dedup-llm`, `graphify label`, and `graphify cluster-only` without `--no-label` can all do that. Set
`GRAPHIFY_BACKEND=none` when running `graphify` by hand. `update` keeps an existing semantic layer but `rebuild` discards it,
and `status` does not describe it. Semantic coverage of the documentation may be evaluated as a separate,
owner-approved change.

Also prohibited here: Graphify Cloud, a hosted MCP server, `--global` or global graph merging,
`--postgres` and any other live database extraction.

## Do not run the Graphify installers in this repository

| Command | Effect |
|---|---|
| `graphify claude install` | Edits `CLAUDE.md` and adds Claude hooks, with a machine-specific path, to `.claude/settings.json` |
| `graphify hook install` | Writes four rebuild hooks into `.githooks/`, a merge driver into `.git/config` and a line into `.gitattributes` |
| `graphify install` | Copies the skill into the user's global configuration |

If they were run, restore the tracked files, delete the four `.githooks/post-*` files and remove the
driver with `git config --remove-section merge.graphify`. Untracked hook files make the pre-commit hook
refuse commits.

## Known limitations

- HTTP calls, events and SQL access between services are not edges. `affected` on a Wallet type does not
  list the Transactions saga that calls Wallet over HTTP.
- `.sql` migrations are in scope but contribute no nodes: Graphify needs its optional `sql` extra, which
  is not part of the tested installation.
- Markdown is not indexed, so ADR and specification discovery does not work.
- Dockerfiles, `config/*.toml` and some XML files are not classified.
- Community names are placeholders or hub names. Labels saved by an earlier manual run are reused until
  `rebuild`.
- The AST cache is not rolled back after a failed `update`.
- `graphify benchmark` compares with reading the whole corpus, which nobody does. Do not quote it as a
  saving.

## Troubleshooting

| Symptom | Action |
|---|---|
| `ABSENT` | Run `update`, or work without the graph |
| `INVALID` | Run `rebuild` |
| `STALE` with no matching record | The graph was built outside the script: run `update` |
| `update` refuses a smaller graph | Check that the deletions are intended, then run `rebuild` |
| Lock without an owner | Make sure no refresh is running, then remove `graphify-out/ebenyra-code-graph/.ebenyra-lock` |

## Rollback

Delete `graphify-out/ebenyra-code-graph/` to discard the generated graph. To remove the integration, revert the commits that
added the integration. They cover `.graphifyignore`, `.graphifyrc`, `scripts/graphify.*`,
`tests/graphify/`, the test line in `scripts/check-local.sh`, this document and the pointers to it in
`CLAUDE.md`, `.claude/agents/`, `docs/engineering/` and `docs/delivery/implementation-progress.md`.
Revert them together: the gate fails if the test line stays and the test goes.
