# Claude Code workflow and cost control

The shared .claude/settings.json requests opusplan and plan permission mode. Official references: https://code.claude.com/docs/en/model-config ; https://code.claude.com/docs/en/sub-agents ; https://code.claude.com/docs/en/settings ; https://code.claude.com/docs/en/skills .

| Activity | Model / agent |
|---|---|
| Main planning | Opus via opusplan |
| Approved execution | Sonnet via opusplan or backend-implementer |
| Repository reading and exploration | Haiku via repo-reader / Explore |
| Architecture, math, operations, security review | Opus via specialist agents |

Use explicit delegation. Model aliases are not pinned IDs; provider, environment and higher-priority settings may override them. The main agent still reads context as needed, so this is not a guarantee that all reads are billed to Haiku. Do not force a universal subagent model; that would defeat specialist assignments. Avoid whole-corpus scans, return short evidence and open questions, compact after recording decisions, do not duplicate specialist work. No OmniRoute or credential configuration is performed by this repo.

Local smoke check: run claude --version; launch from repository root; inspect /status, /model, /agents, /skills and /tasks while agents run where available. Verify project settings and actual models; check plan mode and read-only agent restrictions. If a provider cannot resolve aliases, stop and resolve explicitly. Do not bypass permissions.

First session prompt: "Read CLAUDE.md and the constitution. Stay in plan mode. Delegate inventory to repo-reader and propose Phase 001 technology selection and F0 specification with architect. Report source gaps, ADRs and acceptance gates in English. Do not write code or change files until I approve."

For broad repository questions the main session may use the optional [knowledge graph](knowledge-graph.md) and pass short excerpts to read-only agents. It does not change model assignments or agent permissions.
