---
paths:
  - "pom.xml"
  - "config/**"
  - "lombok.config"
  - ".github/codeql/**"
  - ".github/workflows/codeql.yml"
  - "docs/security/**"
  - "scripts/guards/**"
---

# Static analysis and code scanning

### Static Analysis (SpotBugs + find-sec-bugs)

* **Gate:** `spotbugs-maven-plugin` 4.10.5.0 + `findsecbugs-plugin` 1.14.0 run on every `./mvnw verify` (Medium+HIGH findings block the build). No separate CI job — SpotBugs runs inside the existing `verify` step.
* **Minimum plugin version 4.10.1:** SpotBugs 4.9.8.x does not load the find-sec-bugs detector pack at all (fixed by spotbugs/spotbugs#4191). Never downgrade below 4.10.1 — the security patterns go silent without any build error. A `verify`-phase guard (`scripts/guards/findsecbugs-loaded-guard.sh`) fails the build if `target/spotbugsXml.xml` does not name the detector pack.
* **Suppressions:** Live in `config/spotbugs-exclude.xml`. Every `<Match>` entry MUST have an XML rationale comment with a code-cross-reference to where the intentional pattern lives. No `@SuppressWarnings("all")` ever — use targeted `@SuppressFBWarnings({"SPECIFIC_CODE"}, justification="...")` in source or a `<Match>` entry in the filter file.
* **`lombok.config` invariant:** `lombok.config` at project root sets `lombok.extern.findbugs.addSuppressFBWarnings=true`. Do NOT remove or modify the two SpotBugs-related lines without a new phase that re-baselines suppressions — removing them re-introduces ~40–80 `EI_EXPOSE_REP*` false positives from Lombok-generated entity getters.

### CodeQL SAST (Code Scanning)

* **Gate:** `github/codeql-action@v4` runs on push to `master`, on pull_request against `master`, and on daily 02:00 UTC cron via `.github/workflows/codeql.yml` (language `java-kotlin`, query suite `security-extended`). The gate step runs `scripts/ci/codeql-gate.sh` (tested by `CodeqlGateScriptTest`) and fails the workflow when a new open HIGH or CRITICAL alert appears: on a pull request, an alert number the base branch does not have; on a push, an alert number that was not open before the analysis. Any alert-API failure fails the gate. Scheduled and manual scans run the gate against all open HIGH/CRITICAL alerts and fail until those alerts are resolved or explicitly dismissed. Push/PR checks retain the existing new-alert baseline semantics.
* **Suppressions** live in `.github/codeql/codeql-config.yml` `query-filters`. Every suppressed finding requires a `// CodeQL FP: <rule-id> — <reason>; see docs/security/sast-acceptance.md` source marker on the line directly above the protected method or block, AND a matching table row in `docs/security/sast-acceptance.md`. UI dismissals are equally valid but MUST also be reflected in `sast-acceptance.md` (Update-on-Triage discipline — partial-writes are forbidden).
* **Acceptance doc** at `docs/security/sast-acceptance.md` is the single source of truth for SAST triage decisions: per-pattern sections (SSRF | ZIP-Slip | BCrypt-N/A | Others), per-finding rows with Alert-ID + Rule + Location + Bucket + Rationale + Source-Marker. Every suppression PR MUST include a parallel `sast-acceptance.md` edit. The acceptance doc is the human-readable counterpart to the machine-readable `codeql-config.yml`.

### Checkstyle (Unused-Import Gate)

* **Gate:** `maven-checkstyle-plugin` (Checkstyle core 14.5.0, overridden for Java 25) runs on every `./mvnw verify` — bound to the `validate` phase via `config/checkstyle.xml` with `failOnViolation=true` at severity `error`, no opt-in profile, locally and in CI. The ruleset is intentionally minimal: only `UnusedImports` (with `processJavadoc=true`, so `{@link}`/`@see` references count as usage) and `RedundantImport`. It covers BOTH `src/main/java` and `src/test/java` (`includeTestSourceDirectory=true`). Broader style checks (naming, whitespace, Javadoc-presence) are deliberately out of scope. The plugin/core split is `maven-checkstyle-plugin` 3.6.0 with a `com.puppycrawl.tools:checkstyle:14.5.0` dependency override (the bundled 9.3 cannot parse Java 25). Tradeoff of `processJavadoc=true`: an import referenced ONLY in a Javadoc `{@link}`/`@see` is treated as used and will NOT be flagged — accepted, because `false` produced 25 false positives on Jackson MixIn + IT classes whose imports exist solely for `{@link}` references. A second `validate`-phase exec guard (`checkstyle-gate-guard` in `pom.xml`) protects this config from silent drift (failOnViolation/includeTestSourceDirectory weakening, module removal).
* **Future phases MUST NOT introduce unused or redundant imports** — the build fails in `validate`. This applies to subagents too.
* **One-shot cleanup** is OpenRewrite `org.openrewrite.java.RemoveUnusedImports` run IN ISOLATION: `./mvnw -Prewrite rewrite:run -Drewrite.activeRecipes=org.openrewrite.java.RemoveUnusedImports`. NEVER use the broad `org.ctc.RewriteCleanup` recipe for import cleanup — it activates `CommonStaticAnalysis` (~70 sub-recipes) and would rewrite non-import code. Note: `RemoveUnusedImports` is conservative with static imports and may miss some Checkstyle flags — remove those by hand (import-line deletions only).
