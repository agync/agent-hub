# Vendored: agentfs-sdk

A trimmed, patched copy of the upstream AgentFS Rust SDK, used so the hub
links exactly one database engine version.

## Provenance

- Upstream: `github.com/tursodatabase/agentfs`, path `sdk/rust`.
- Version: `0.6.4`.
- License: MIT, as declared in the upstream crate manifest. Upstream ships no
  license file, so the standard MIT text is included here with the upstream
  project attributed as the holder.

## Changes from upstream

1. `turso` is pinned to the single engine version the hub uses
   (`=0.9.0-pre.13`) instead of the `0.4.4` upstream pins. This is the whole
   reason for vendoring: the hub store needs the engine's native full-text
   search, which the pinned-upstream engine version does not have, and linking
   both would put two engine copies in one binary. The 0.4 to 0.9 API is
   source-compatible for everything this crate uses; no source change was
   needed. In `0.9.0-pre.13`, `turso::sync` requires a TLS crypto provider
   feature (`tls-aws-lc` or `tls-ring`), which `turso`'s default features
   supply via `tls-aws-lc`; `turso::Error` adds `Mismatch(String)`; and
   `Builder::experimental_generated_columns` is a backwards-compatible no-op.
2. Development-only material is removed: `benches/`, `[dev-dependencies]`,
   `[[bench]]`, and `[profile.bench]`. The library and its runtime
   dependencies are unchanged.

## Engine upgrades

A `turso` upgrade can compile cleanly and pass every fresh-store test while
breaking existing stores on startup if the on-disk FTS index format changed
(as `0.8.0-pre.11` to `0.9.0-pre.13` did by requiring `doc_identity_hi` and
`doc_identity_lo` fast fields on `search_fts` segments).

Before merging a `turso` bump:

1. Bump the exact pin in both `Cargo.toml` and `vendor/agentfs-sdk/Cargo.toml`,
   and confirm `make lint/engine` reports a single version.
2. Open and query an existing store created by the previous released binary
   (not only a fresh store) with `fts_match` and `agent-hub serve`.
3. Diff Turso's `index_method/fts/` (`format.rs`, `mod.rs`) between the old and
   new crate versions for new required fast fields, control-record magic or
   format-version bumps, or backing-store layout changes.
4. When the FTS format changes, ship a forward schema migration running
   `DROP INDEX IF EXISTS search_fts; CREATE INDEX search_fts ON search_docs USING fts (title, body);`
   so `SUPPORTED_MAX` advances and `AppState::open` backs up existing stores
   before migrating, and extend `is_fts_rebuild_error` in `src/store/mod.rs`
   for any new engine rebuild error wording.
5. In tests, simulate an incompatible FTS layout by checkpointing, closing, and
   patching the on-disk 28-byte `TFTSCTL2` control record (`format_version` and
   FNV-1a-64 checksum) rather than running SQL DML on
   `__turso_internal_fts_dir_*`, which Turso forbids.

## Maintenance

When upstream moves, reapply change 1 and reassess the API drift, then refresh
`src/`. The `make lint/engine` gate fails the build if a second engine version
enters the dependency tree.
