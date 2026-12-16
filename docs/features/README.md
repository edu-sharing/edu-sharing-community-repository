# Feature specs of the edu-sharing repository

Purpose: the contract says WHAT the interface looks like. A feature spec records WHY a feature exists and
WHICH behaviour it must guarantee, so that nobody refactors that behaviour away unnoticed.

The contract of the repository consists of
- the REST API (`Backend/services/rest/api/src/main/resources/openapi.json`, generated, not edited by hand),
- the configuration (`config/defaults/**/edu-sharing.reference.conf`),
- the environment variables and Helm values of the deployment.

## Files
- One file per feature in `docs/features/`: `F-NNN-<slug>.md` (three digits, lower-case slug), e.g. `F-001-oauth2-token-exchange.md`.
- Fixed sections, in this order: header line (`Status · Origin · Owner`), `Story`, `Acceptance criteria`, `Non-goals`,
  `Contracts`, `Traceability`; optional `Open points` before `Non-goals`.
- Language: English. The repository is mirrored publicly: no issue-tracker keys, wiki ids, internal URLs or hostnames, person names,
  credentials or customer data in a spec. Use placeholders such as `https://repository.example.org/edu-sharing`.
- `Origin` gives the reason for the feature in own words. The link runs the other way: the tracker item references the spec path.
- `Owner` is a role (e.g. "Repository maintainers"), never a person.
- `Contracts` lists the affected parts of the contract (REST endpoints, configuration keys, environment variables, Helm values).
- Existing behaviour is not documented retroactively. Specs are written for new features (and when behaviour is changed deliberately).

## Status values
- `draft`: written ahead of implementation, not yet agreed.
- `accepted`: agreed. A spec written for a planned change becomes `accepted` in the merge request that implements it, once the plan was approved.
- `superseded`: replaced; name the successor.

## Acceptance criteria (ACs)
- One observable behaviour per AC: precondition or request, then status code, response, persisted state or exit behaviour.
- AC ids (`AC-1`, `AC-2`, ...) are stable and unique within a spec. Never renumber. A dropped AC stays in place, marked `withdrawn`
  directly after the id with a short reason (`- AC-7 withdrawn (reason)`). Bundled ACs may be split only while the spec is `draft`.
- Every AC maps to at least one test in the Traceability table; a missing test is written as `missing`, never hidden.
- Unclear or planned behaviour goes under `Open points`, not into an AC.

## Tests carry the ids
An AC counts as tested only if its id appears in a test NAME, in the form `F-NNN AC-N`. Three sources are scanned:

1. Java / JUnit 5 under `Backend/**/src/test/**/*.java`: `@DisplayName("F-001 AC-3 ...")` directly on the test method
   (`@Test`, `@ParameterizedTest`, `@RepeatedTest` or `@TestFactory`). A `@DisplayName` on the class does not count, and neither does
   a test with `@Disabled`. Java tests are structured with `// Arrange`, `// Act`, `// Assert`.
2. Frontend server (`node:test`) under `Frontend-Server/src/**/*.test.ts`: `test('F-001 AC-3 ...', ...)` and `it('F-001 AC-3 ...', ...)`,
   also the `.each(table)('F-001 AC-3 ... %j', ...)` variants. `test.skip` and `test.only` do not count.
3. Frontend (Jasmine/Karma) under `Frontend/**/*.spec.ts` (`node_modules` is ignored): `it('F-001 AC-3 ...', ...)`.
   `xit` (skipped) and `fit` (focused) do NOT count: a skipped test does not guard anything, and a focused test must not be committed.

`describe()` titles do not count. A test covering several ACs lists them in a row: `F-001 AC-2 AC-3 ...`. Comments, other strings and
the Traceability table do not count. `AC-1` does not match `AC-10`, `F-001` does not match `F-0010`.

## CI job `features`
`ci/check-feature-acs.sh` runs in the GitLab job `features` (early, `needs: []`, no build, no install step); the job also runs the tests of
the script (`ci/check-feature-acs.test.sh`). The check fails if
- an active AC (not `withdrawn`) has no test name that carries its id,
- an id is unknown (a test names an AC that no spec lists) or an AC id appears twice in its spec,
- a spec has no active AC,
- a file `docs/features/F-*.md` is not named `F-<three digits>-<lower-case slug>.md`,
- several spec files share the same `F-NNN`,
- an AC id that existed in a spec or in a test name in the reference state is gone and not marked `withdrawn` (removal check, see below).

The removal check compares with a reference state: the merge request target branch (`origin/<branch>`, from
`CI_MERGE_REQUEST_TARGET_BRANCH_NAME`) or, in a branch pipeline, the state before the push (`CI_COMMIT_BEFORE_SHA`; the job fetches that
single commit). If that commit cannot be fetched the job fails. For a new branch (all-zero sha) or without the variable the removal check is
skipped (a message says so); all other checks still run.

Without any `docs/features/F-*.md` the job is green with "features: no specs yet".

## Rules
1. Behaviour covered by a spec changes only after the spec is changed and agreed.
2. AC tests are never weakened, renamed away from their AC id or deleted. If an AC no longer holds, withdraw it in the spec first, then change the test.
3. A new feature starts with a spec (`draft`), then the contract (REST API, configuration, Helm values), then the code.
4. A new or changed spec counts as a contract change for planning.
5. Specs use synthetic data only.
