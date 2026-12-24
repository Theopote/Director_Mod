# Actor Project Asset Snapshot Design

**Phase**: 2.8-C.2.0  
**Baseline**: `253d5cc2`  
**Status**: Architecture only — do not implement in C.2.0

---

## Goal

Mirror NLE semantics:

**Reusable asset library + project instances + project asset snapshots**

- Project A and Project B may reference the same source materials.
- Saving / editing Project B must not silently mutate Project A’s finished work.
- New project must not wipe long-lived reusable materials.
- Opening a project must not overwrite the global reusable library with another project’s snapshot.
- World-coordinate paths default to **project-private**.
- Path *templates* (cross-project reuse) are optional later — out of C.2.0/C.2.1 scope.

---

## Tier model

### A. Project-private instances

| Asset | Rationale |
|---|---|
| Actors & groups | Creative cast belongs to the video project |
| Timeline & clips | Project timeline |
| Containers | Spatial project state |
| World-coordinate path library | Bound to Minecraft coords of this shoot |
| Route clip local geometry | Independent / baked paths |
| Embedded bone animations | Shot-specific |
| Clip props / event params | Shot-specific |

### B. Reusable materials (world or user library)

| Asset | Rationale |
|---|---|
| Shared skeletal animations | Reuse across projects |
| Custom rigs / models | Character kits |
| Skins / textures | Appearance kits |
| Built-in presets | Mod content |
| (Future) Path templates | De-worlded / relative paths only |

### C. Project asset snapshot (dependency closure)

On Save / Save As, the archive stores enough of B to reproduce the project later:

1. Project-private instances (A).
2. Frozen copies (or content-addressed hashes + blobs) of every reusable asset **referenced** by the project.
3. Explicit markers for empty vs missing domains (see compat).

Opening a project:

1. Loads project-private instances into the workspace.
2. Loads snapshot materials into a **project overlay** (not a blind replace of the global reusable library).
3. Resolves references: snapshot hit → use overlay; else global library; else diagnose missing.

Editing a reusable asset from the project UI must choose policy:

- **Edit snapshot copy** (default for finished-work safety), or
- **Edit global library** (explicit “edit source material”).

C.2.3 will pick the UX; C.2.0 only requires the data model to allow both.

---

## Path-specific rules

| Case | Behavior |
|---|---|
| Save project with paths | Always write `actor_paths.json` entry (including explicit empty `{version,paths:[]}`) |
| Open old archive without entry | Compat mode (C2-A02) — do **not** treat as intentional empty |
| Open archive with empty entry | Clear project path domain intentionally |
| Open archive with non-empty entry | Replace project path domain from snapshot |
| New project | Clear **project path workspace**; do **not** delete reusable path templates (when they exist) |
| Cross-project path reuse | Future “import path template”; not forced world sharing |

---

## Archive format recommendation (C2-A07)

**Recommend Scheme A+ (extend Format v2 optional entries with presence flags)** — see recovery plan / audit report for comparison.

- Keep Format v2; add optional entries + manifest flags for presence/empty.
- Do **not** bump Timeline Schema.
- Do **not** introduce a database or large DAM framework.
- Defer Format v3 until multiple domains (actors, animations, rigs) need a unified snapshot manifest.

Scheme B (new format) is reserved if presence-flag extension becomes too ambiguous.  
Scheme C (standalone snapshot index file) is attractive for C.2.3 multi-domain closure but unnecessary for path-only C.2.1.

---

## Non-goals

- Auto-delete unused reusable assets
- Forced world-global sharing of coordinate paths
- Implementing C.2.1–C.2.4 in this phase
- Changing path sampler / gait / motion (frozen after E.R)

---

## Success criteria (for later phases)

1. Save As → two archives diverge after subsequent edits.  
2. Edit animation in B → A reopen shows A’s snapshotted animation.  
3. New project → reusable library intact; project path domain empty.  
4. Missing asset → explicit diagnosis, no silent ID reuse from wrong project.  
5. Crash mid project-switch → all coordinated domains restore together (paths included).
