#!/usr/bin/env bash
# Tests for ci/check-feature-acs.sh: builds small fixture repositories in a temporary
# directory and checks exit code and output of the checker for every rule.
# Usage: ci/check-feature-acs.test.sh
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
checker="$here/check-feature-acs.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

passed=0
failed=0
fixture=""

new_fixture() {
  fixture="$work/$1"
  mkdir -p "$fixture"
  git -C "$fixture" init -q -b main
  git -C "$fixture" config user.email "test@example.org"
  git -C "$fixture" config user.name "Test"
}

# put <path> <content>   (relative to the current fixture)
put() {
  mkdir -p "$fixture/$(dirname "$1")"
  printf '%s\n' "$2" >"$fixture/$1"
}

spec() { # spec <name> <ac lines...>
  local name="$1" body="# Feature"
  shift
  body+=$'\n\nStatus: draft\n\n## Story\n\nText.\n\n## Acceptance criteria\n'
  for l in "$@"; do body+=$'\n'"$l"; done
  body+=$'\n\n## Non-goals\n\n- AC-99 is not a criterion here\n'
  put "docs/features/$name" "$body"
}

java_test() { # java_test <file> <class annotation line> <method annotation line>
  put "Backend/services/core/src/test/java/org/example/$1.java" "package org.example;
import org.junit.jupiter.api.*;
$2
class ${1} {
    @Test
    $3
    void some_test() {
        // Arrange
        // Act
        // Assert
    }
}"
}

# run <expected exit> <expected output substring> <description> [env...]
run() {
  local want_rc="$1" want_out="$2" desc="$3" out rc=0
  shift 3
  out="$(cd "$fixture" && env "$@" bash "$checker" 2>&1)" || rc=$?
  if [ "$rc" -eq "$want_rc" ] && printf '%s\n' "$out" | grep -Fq -- "$want_out"; then
    passed=$((passed + 1))
    echo "ok   - $desc"
  else
    failed=$((failed + 1))
    echo "FAIL - $desc (exit $rc, wanted $want_rc, expected output: $want_out)"
    printf '%s\n' "$out" | sed 's/^/       | /'
  fi
}

# --- no specs ---------------------------------------------------------------
new_fixture nospecs
run 0 "features: no specs yet" "no specs: green"

new_fixture nospecs-with-tests
java_test SomeTest "" '@DisplayName("a plain test")'
run 0 "features: no specs yet" "no specs but tests without ids: green"

# --- Java ---------------------------------------------------------------------
new_fixture java-ok
spec F-001-demo.md "- AC-1 first" "- AC-2 second" "- AC-3 third withdrawn"
java_test DemoTest "" '@DisplayName("F-001 AC-1 does it")'
put Backend/services/core/src/test/java/org/example/MoreTest.java 'package org.example;
class MoreTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.api.DisplayName("""
        F-001 AC-2 text block
        """)
    void param(String s) {}
}'
run 1 "AC-3" "withdrawn marker needs the word right after the id (AC-3 'third withdrawn' is active)"
spec F-001-demo.md "- AC-1 first" "- AC-2 second" "- AC-3 withdrawn (dropped)"
run 0 "features: ok (1 specs, 2 ACs)" "java: method-level DisplayName, text block, qualified annotations, withdrawn"

new_fixture java-class-level
spec F-001-demo.md "- AC-1 first"
java_test DemoTest '@DisplayName("F-001 AC-1 on the class")' ''
run 1 "F-001 AC-1: active AC has no test" "java: DisplayName on the class does not count"

new_fixture java-method-types
spec F-001-demo.md "- AC-1 a" "- AC-2 b" "- AC-3 c" "- AC-4 d" "- AC-5 e"
put Backend/x/src/test/java/T.java 'class T {
    @RepeatedTest(3) @DisplayName("F-001 AC-1 repeated")
    void a() {}

    @TestFactory
    @DisplayName("F-001 AC-2 factory")
    java.util.List<Object> b() { return null; }

    @Test @DisplayName("F-001 AC-3 \"quoted\" and '"'"'single'"'"'")
    public static <T extends Comparable<T>, U> void c() {}

    @ParameterizedTest(name = "x, {0}")
    @ValueSource(strings = {"a", "b"})
    @DisplayName("F-001 AC-4 AC-5 two in a row: with punctuation")
    void d(String s) { char q = '"'"'"'"'"'; }
}'
run 0 "features: ok (1 specs, 5 ACs)" "java: RepeatedTest, TestFactory, escapes, generics, several ACs in one name"

new_fixture java-not-a-test
spec F-001-demo.md "- AC-1 a"
put Backend/x/src/test/java/T.java 'class T {
    @DisplayName("F-001 AC-1 but no @Test")
    void helper() {}

    @Test
    @Disabled
    @DisplayName("F-001 AC-1 disabled")
    void off() {}

    // @DisplayName("F-001 AC-1 in a comment")
    @Test void c() { String s = "@DisplayName(\"F-001 AC-1\")"; }

    @DisplayName("F-001 AC-1 on a field")
    private String f;
}'
run 1 "F-001 AC-1: active AC has no test" "java: helper without @Test, @Disabled, comment, string and field do not count"

new_fixture java-main
spec F-001-demo.md "- AC-1 a"
put Backend/x/src/main/java/T.java 'class T { @Test @DisplayName("F-001 AC-1 in main") void a() {} }'
run 1 "F-001 AC-1: active AC has no test" "java: only src/test counts"

# --- node:test ----------------------------------------------------------------------
new_fixture node
spec F-001-demo.md "- AC-1 a" "- AC-2 b" "- AC-3 c" "- AC-4 d"
put Frontend-Server/src/a.test.ts "import test, { describe, it } from 'node:test';
describe('F-001 AC-4 describe does not count', () => {
  test('F-001 AC-1 plain', () => {});
  it(\"F-001 AC-2 AC-3 double quoted\", () => {});
});
test.skip('F-001 AC-4 skipped', () => {});"
run 1 "F-001 AC-4: active AC has no test" "node:test: describe and skip do not count"
put Frontend-Server/src/b.test.ts "test.each([1, 2])('F-001 AC-4 each %d', () => {});"
run 0 "features: ok (1 specs, 4 ACs)" "node:test: test/it/each, several ACs"
put Frontend-Server/src/c.ts "test('F-001 AC-4 not a test file', () => {});"
rm "$fixture/Frontend-Server/src/b.test.ts"
run 1 "F-001 AC-4: active AC has no test" "node:test: only *.test.ts counts"

# --- Jasmine ----------------------------------------------------------------------
new_fixture jasmine
spec F-001-demo.md "- AC-1 a" "- AC-2 b"
put Frontend/src/app/a.spec.ts "describe('F-001 AC-1 suite', () => {
  it('F-001 AC-1 runs', () => {});
  xit('F-001 AC-2 skipped', () => {});
  fit('F-001 AC-2 focused', () => {});
});"
run 1 "F-001 AC-2: active AC has no test" "jasmine: xit and fit do not count, describe does not count"
put Frontend/src/app/b.spec.ts "it('F-001 AC-2 runs too', () => {});"
run 0 "features: ok (1 specs, 2 ACs)" "jasmine: it counts"
put Frontend/node_modules/pkg/c.spec.ts "it('F-001 AC-7 in node_modules', () => {});"
run 0 "features: ok (1 specs, 2 ACs)" "node_modules is ignored"

# --- error cases ----------------------------------------------------------------
new_fixture word-boundaries
spec F-001-demo.md "- AC-1 a" "- AC-10 b"
put Frontend/src/a.spec.ts "it('F-001 AC-10 only', () => {});"
run 1 "F-001 AC-1: active AC has no test" "AC-1 does not match AC-10"
new_fixture word-boundaries2
spec F-001-demo.md "- AC-1 a"
put Frontend/src/a.spec.ts "it('F-0010 AC-1 other spec', () => {});"
run 1 "F-0010 AC-1: test names an unknown spec" "F-001 does not match F-0010"

new_fixture unknown-id
spec F-001-demo.md "- AC-1 a"
put Frontend/src/a.spec.ts "it('F-001 AC-1 ok', () => {}); it('F-001 AC-2 unknown ac', () => {}); it('F-002 AC-1 unknown spec', () => {});"
run 1 "F-001 AC-2: test names an AC that its spec does not list" "unknown AC id in a test name"
run 1 "F-002 AC-1: test names an unknown spec" "unknown spec id in a test name"

new_fixture duplicate-ac
spec F-001-demo.md "- AC-1 a" "- AC-1 again"
put Frontend/src/a.spec.ts "it('F-001 AC-1 ok', () => {});"
run 1 "F-001 AC-1: duplicate AC id" "duplicate AC id in a spec"

new_fixture no-active-ac
spec F-001-demo.md "- AC-1 withdrawn (gone)"
run 1 "spec has no active AC" "spec without active AC"

new_fixture bad-name
spec F-1-demo.md "- AC-1 a"
spec F-002-Upper.md "- AC-1 a"
run 1 "docs/features/F-002-Upper.md: invalid spec file name" "invalid spec file name (upper case)"
run 1 "docs/features/F-1-demo.md: invalid spec file name" "invalid spec file name (digits)"

new_fixture duplicate-spec
spec F-001-one.md "- AC-1 a"
spec F-001-two.md "- AC-1 a"
put Frontend/src/a.spec.ts "it('F-001 AC-1 ok', () => {});"
run 1 "several spec files share this id" "duplicate F-NNN"

new_fixture ac-section-only
spec F-001-demo.md "- AC-1 a"
put docs/features/F-001-demo.md "# Feature

## Story

- AC-1 in the wrong section

## Acceptance criteria

- AC-2 real"
put Frontend/src/a.spec.ts "it('F-001 AC-2 ok', () => {});"
run 0 "features: ok (1 specs, 1 ACs)" "only the Acceptance criteria section lists ACs"

# --- merge request removal check -----------------------------------------------
new_fixture removal
spec F-001-demo.md "- AC-1 a" "- AC-2 b"
put Frontend/src/a.spec.ts "it('F-001 AC-1 ok', () => {}); it('F-001 AC-2 ok', () => {});"
put Backend/x/src/test/java/T.java 'class T { @Test @DisplayName("F-001 AC-2 java") void a() {} }'
git -C "$fixture" add -A
git -C "$fixture" commit -q -m base
git -C "$fixture" update-ref refs/remotes/origin/main HEAD
MR=CI_MERGE_REQUEST_TARGET_BRANCH_NAME=main
run 0 "features: ok (1 specs, 2 ACs)" "removal: unchanged branch is green" "$MR"
spec F-001-demo.md "- AC-1 a"
put Frontend/src/a.spec.ts "it('F-001 AC-1 ok', () => {});"
run 1 "F-001 AC-2: test names an AC that its spec does not list" "removal: AC-2 dropped from the spec but still named by a test" "$MR"
rm "$fixture/Backend/x/src/test/java/T.java"
run 1 "F-001 AC-2: existed on origin/main but is gone and not marked withdrawn" "removal: AC removed from spec and tests" "$MR"
spec F-001-demo.md "- AC-1 a" "- AC-2 withdrawn (dropped)"
run 0 "features: ok (1 specs, 1 ACs)" "removal: withdrawn AC is fine" "$MR"
rm "$fixture/docs/features/F-001-demo.md"
spec F-001-demo.md "- AC-1 a" "- AC-2 b"
put Frontend/src/a.spec.ts "it('F-001 AC-1 ok', () => {}); it('F-001 AC-2 ok', () => {});"
git -C "$fixture" checkout -q -b feature
put Backend/x/src/test/java/T.java 'class T {}'
rm "$fixture/Frontend/src/a.spec.ts"
put Frontend/src/a.spec.ts "it('F-001 AC-1 ok', () => {});"
spec F-001-demo.md "- AC-1 a" "- AC-2 b"
run 1 "F-001 AC-2: active AC has no test" "removal: test name removed while the spec keeps the AC" "$MR"
run 1 "origin/missing: target branch not available" "removal: unknown target branch" CI_MERGE_REQUEST_TARGET_BRANCH_NAME=missing

# --- branch pipeline removal check (CI_COMMIT_BEFORE_SHA) ----------------------------
ZERO=0000000000000000000000000000000000000000
new_fixture before-sha
spec F-001-demo.md "- AC-1 a" "- AC-2 b"
put Frontend/src/a.spec.ts "it('F-001 AC-1 ok', () => {}); it('F-001 AC-2 ok', () => {});"
git -C "$fixture" add -A
git -C "$fixture" commit -q -m base
BEFORE="$(git -C "$fixture" rev-parse HEAD)"
spec F-001-demo.md "- AC-1 a"
put Frontend/src/a.spec.ts "it('F-001 AC-1 ok', () => {});"
git -C "$fixture" commit -q -am drop
run 1 "F-001 AC-2: existed on $BEFORE but is gone and not marked withdrawn" "before-sha (local): removed AC fails" "CI_COMMIT_BEFORE_SHA=$BEFORE"
run 0 "features: no previous commit, skipping removal check" "before-sha all zeros: skipped" "CI_COMMIT_BEFORE_SHA=$ZERO"
run 0 "features: no previous commit, skipping removal check" "before-sha empty: skipped" "CI_COMMIT_BEFORE_SHA="
run 0 "features: no previous commit, skipping removal check" "before-sha unset: skipped"
run 1 "commit before the push not available" "before-sha unknown: fails" "CI_COMMIT_BEFORE_SHA=1234567890123456789012345678901234567890"
spec F-001-demo.md "- AC-1 a" "- AC-2 withdrawn (dropped)"
git -C "$fixture" commit -q -am withdraw
run 0 "features: ok (1 specs, 1 ACs)" "before-sha (local): withdrawn AC is fine" "CI_COMMIT_BEFORE_SHA=$BEFORE"

# fetch path: the before commit is only on origin, the clone is shallow
git clone -q --bare "$fixture" "$work/before-sha-origin.git"
git -C "$work/before-sha-origin.git" config uploadpack.allowAnySHA1InWant true
git clone -q --depth 1 "file://$work/before-sha-origin.git" "$work/before-sha-clone"
fixture="$work/before-sha-clone"
git -C "$fixture" cat-file -e "$BEFORE^{commit}" 2>/dev/null && echo "WARN: before commit unexpectedly present in the shallow clone"
spec F-001-demo.md "- AC-1 a"
put Frontend/src/a.spec.ts "it('F-001 AC-1 ok', () => {});"
git -C "$fixture" config user.email "test@example.org"
git -C "$fixture" config user.name "Test"
git -C "$fixture" commit -q -am drop-again
run 1 "F-001 AC-2: existed on $BEFORE but is gone and not marked withdrawn" "before-sha (fetched into a shallow clone): removed AC fails" "CI_COMMIT_BEFORE_SHA=$BEFORE"

echo
echo "passed: $passed, failed: $failed"
[ "$failed" -eq 0 ]
