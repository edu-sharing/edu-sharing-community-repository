#!/usr/bin/env bash
# Checks that every active acceptance criterion (AC) of a feature spec in
# docs/features/F-NNN-*.md is carried by a test NAME in one of these sources:
#   - Java / JUnit 5:  Backend/**/src/test/**/*.java        (@DisplayName on the test method)
#   - node:test:       Frontend-Server/src/**/*.test.ts     (test(), it(), .each variants)
#   - Jasmine/Karma:   Frontend/**/*.spec.ts                (it(), .each variants; xit/fit do not count)
# See docs/features/README.md for the rules.
#
# Usage: ci/check-feature-acs.sh [root]   (root defaults to the current directory)
# Env:   CI_MERGE_REQUEST_TARGET_BRANCH_NAME  removal check against origin/<branch> (merge request pipelines)
#        CI_COMMIT_BEFORE_SHA                 otherwise: removal check against the state before the push (branch
#                                             pipelines); all zeros or unset = no previous commit, check skipped
set -euo pipefail

root="${1:-.}"
cd "$root"

errors=()
err() { errors+=("$1"); }

SPEC_NAME_RE='^F-[0-9]{3}-[a-z0-9]+(-[a-z0-9]+)*\.md$'

# Prints "file<TAB>spec<TAB>ac<TAB>status" per AC of every valid spec below <base>.
# Invalid spec file names are reported on fd 3 as "file".
collect_specs() {
  local base="$1" f name spec
  [ -d "$base/docs/features" ] || return 0
  while IFS= read -r f; do
    name="$(basename "$f")"
    if ! printf '%s\n' "$name" | grep -Eq "$SPEC_NAME_RE"; then
      printf '%s\n' "docs/features/$name" >&3
      continue
    fi
    spec="${name:0:5}"
    awk -v file="docs/features/$name" -v spec="$spec" '
      /^## / { insec = ($0 ~ /^## Acceptance criteria[ \t]*$/); next }
      insec && /^- AC-[0-9]+([^0-9]|$)/ {
        rest = substr($0, 3)
        match(rest, /^AC-[0-9]+/)
        id = substr(rest, 1, RLENGTH)
        tail = substr(rest, RLENGTH + 1)
        status = (tail ~ /^[ \t]+withdrawn([^A-Za-z0-9_-]|$)/) ? "withdrawn" : "active"
        printf "%s\t%s\t%s\t%s\n", file, spec, id, status
      }
    ' "$base/docs/features/$name"
  done < <(find "$base/docs/features" -maxdepth 1 -type f -name 'F-*.md' | LC_ALL=C sort)
}

# Prints "file<TAB>spec<TAB>ac" for every id found in a test name of one source file.
# Variables: kind = java | ts, f = file name to print.
#   java: an @DisplayName("...") that sits directly on a test method (@Test, @ParameterizedTest, @RepeatedTest,
#         @TestFactory, not @Disabled). A @DisplayName on a class does not count.
#   ts:   only the first string argument of it(), test(), it.each(...)() and test.each(...)() counts.
#         xit, fit, it.skip, it.only and describe() do not count.
read -r -d '' TEST_AWK <<'AWK' || true
function add(t, v) { n++; tt[n] = t; tv[n] = v }
function isp(k, v) { return tt[k] == "P" && tv[k] == v }
function emit(str,    w, cnt, i, word, spec) {
  cnt = split(str, w, /[ \t\r\n]+/)
  spec = ""
  for (i = 1; i <= cnt; i++) {
    word = w[i]
    sub(/[,:;.]+$/, "", word)
    if (word ~ /^F-[0-9]+$/) spec = word
    else if (spec != "" && word ~ /^AC-[0-9]+$/) printf "%s\t%s\t%s\n", f, spec, word
    else spec = ""
  }
}
# Handles one annotation group starting at token k (an "@"); returns the index after the group.
function annotations(k,    e, name, a, b, depth, test, disabled, dn, pos, str, ang, m, found, stop) {
  test = 0; disabled = 0; dn = ""
  e = k
  while (isp(e, "@") && tt[e + 1] == "I" && tv[e + 1] != "interface") {
    e++
    name = tv[e]; e++
    while (isp(e, ".") && tt[e + 1] == "I") { name = tv[e + 1]; e += 2 }
    a = 0
    if (isp(e, "(")) {
      a = e + 1; depth = 0
      while (e <= n) {
        if (isp(e, "(")) depth++
        else if (isp(e, ")")) { depth--; if (depth == 0) break }
        e++
      }
      e++
    }
    if (name == "Test" || name == "ParameterizedTest" || name == "RepeatedTest" || name == "TestFactory") test = 1
    else if (name == "Disabled") disabled = 1
    else if (name == "DisplayName" && a > 0 && tt[a] == "S") {
      str = tv[a]; pos = a + 1
      while (isp(pos, "+") && tt[pos + 1] == "S") { str = str tv[pos + 1]; pos += 2 }
      dn = str
    }
  }
  # method or not? look ahead to the first "(" (method) before a terminator or a type keyword
  found = 0; ang = 0; m = e; stop = 0
  while (m <= n && !stop) {
    if (tt[m] == "I" && (tv[m] == "class" || tv[m] == "interface" || tv[m] == "enum")) stop = 1
    else if (tt[m] == "I" && tv[m] == "record" && tt[m + 1] == "I") stop = 1
    else if (tt[m] == "P") {
      if (tv[m] == "<") ang++
      else if (tv[m] == ">") { if (ang > 0) ang-- }
      else if (ang == 0) {
        if (tv[m] == "(") { found = 1; stop = 1 }
        else if (tv[m] == "{" || tv[m] == ";" || tv[m] == "=" || tv[m] == "," || tv[m] == ")" || tv[m] == "@") stop = 1
      }
    }
    m++
  }
  if (found && test && !disabled && dn != "") emit(dn)
  return e
}
{ s = s $0 "\n" }
END {
  L = length(s); i = 1; n = 0
  while (i <= L) {
    c = substr(s, i, 1); d = substr(s, i, 2)
    if (d == "//") { j = index(substr(s, i), "\n"); if (j == 0) break; i += j; continue }
    if (d == "/*") { j = index(substr(s, i + 2), "*/"); if (j == 0) break; i += j + 3; continue }
    if (kind == "java" && substr(s, i, 3) == "\"\"\"") {
      i += 3; str = ""
      while (i <= L) {
        if (substr(s, i, 1) == "\\") { str = str substr(s, i, 2); i += 2; continue }
        if (substr(s, i, 3) == "\"\"\"") break
        str = str substr(s, i, 1); i++
      }
      i += 3; add("S", str); continue
    }
    if (kind == "java" && c == "\047") {
      i++
      while (i <= L) {
        ch = substr(s, i, 1)
        if (ch == "\\") { i += 2; continue }
        if (ch == "\047") break
        i++
      }
      i++; add("C", ""); continue
    }
    if (c == "\047" || c == "\"" || (kind == "ts" && c == "`")) {
      q = c; i++; str = ""
      while (i <= L) {
        ch = substr(s, i, 1)
        if (ch == "\\") { str = str substr(s, i, 2); i += 2; continue }
        if (ch == q) break
        str = str ch; i++
      }
      i++; add("S", str); continue
    }
    if (c ~ /[A-Za-z0-9_$]/) {
      j = i
      while (j <= L && substr(s, j, 1) ~ /[A-Za-z0-9_$]/) j++
      add("I", substr(s, i, j - i)); i = j; continue
    }
    if (c ~ /[ \t\r\n]/) { i++; continue }
    add("P", c); i++
  }
  if (kind == "java") {
    k = 1
    while (k <= n) {
      if (isp(k, "@") && tt[k + 1] == "I" && tv[k + 1] != "interface") k = annotations(k)
      else k++
    }
    exit
  }
  for (k = 1; k <= n; k++) {
    if (tt[k] != "I" || (tv[k] != "it" && tv[k] != "test")) continue
    if (k > 1 && isp(k - 1, ".")) continue
    m = k + 1
    if (isp(m, "(")) {
      p = m
    } else if (isp(m, ".") && tt[m + 1] == "I" && tv[m + 1] == "each" && isp(m + 2, "(")) {
      p = m + 2; depth = 0
      while (p <= n) {
        if (isp(p, "(")) depth++
        else if (isp(p, ")")) { depth--; if (depth == 0) break }
        p++
      }
      p++
      if (!isp(p, "(")) continue
    } else continue
    if (tt[p + 1] == "S") emit(tv[p + 1])
  }
}
AWK

# Prints "kind<TAB>path" for every candidate test file below <base>; heavy directories are pruned.
list_test_files() {
  local base="$1" tab
  tab="$(printf '\t')"
  local prune=( \( -name node_modules -o -name target -o -name dist -o -name .angular -o -name .git \) -prune -o )
  [ -d "$base/Backend" ] && find "$base/Backend" "${prune[@]}" -type f -name '*.java' -path '*/src/test/*' -print | sed "s/^/java$tab/"
  [ -d "$base/Frontend-Server/src" ] && find "$base/Frontend-Server/src" "${prune[@]}" -type f -name '*.test.ts' -print | sed "s/^/ts$tab/"
  [ -d "$base/Frontend" ] && find "$base/Frontend" "${prune[@]}" -type f -name '*.spec.ts' -print | sed "s/^/ts$tab/"
  return 0
}

collect_test_ids() {
  local base="$1" kind f
  while IFS=$'\t' read -r kind f; do
    # a file without any "F-<digit>" cannot carry an id: skip the (slow) tokenizer
    grep -Eq 'F-[0-9]' "$f" || continue
    awk -v kind="$kind" -v f="${f#"$base"/}" "$TEST_AWK" "$f"
  done < <(list_test_files "$base" | LC_ALL=C sort -t$'\t' -k2)
}

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# --- current state ---------------------------------------------------------
collect_specs . >"$tmp/specs.tsv" 3>"$tmp/badnames.txt"
collect_test_ids . >"$tmp/tests.tsv"

while IFS= read -r f; do
  [ -n "$f" ] && err "$f: invalid spec file name (expected F-NNN-<lower-case-slug>.md)"
done <"$tmp/badnames.txt"

# Same F-NNN in more than one file (counted on valid file names, with or without AC lines).
while IFS= read -r spec; do
  [ -n "$spec" ] || continue
  files="$(find docs/features -maxdepth 1 -name "$spec-*.md" | LC_ALL=C sort | tr '\n' ' ')"
  err "docs/features: $spec: several spec files share this id ($files)"
done < <(
  if [ -d docs/features ]; then
    find docs/features -maxdepth 1 -type f -name 'F-*.md' -exec basename {} \; \
      | grep -E "$SPEC_NAME_RE" | cut -c1-5 | LC_ALL=C sort | uniq -d || true
  fi
)

spec_count=0
ac_count=0
declare -A spec_file=() ac_known=() ac_active=() ac_seen=() spec_has_active=()
while IFS=$'\t' read -r file spec ac status; do
  key="$spec $ac"
  spec_file[$spec]="$file"
  if [ -n "${ac_seen[$key]:-}" ]; then
    err "$file: $spec $ac: duplicate AC id"
    continue
  fi
  ac_seen[$key]=1
  ac_known[$key]=1
  if [ "$status" = "active" ]; then
    ac_active[$key]="$file"
    spec_has_active[$spec]=1
    ac_count=$((ac_count + 1))
  fi
done <"$tmp/specs.tsv"

# Specs without any AC line are not in specs.tsv; look at the file names too.
for f in docs/features/F-[0-9][0-9][0-9]-*.md; do
  [ -f "$f" ] || continue
  name="$(basename "$f")"
  printf '%s\n' "$name" | grep -Eq "$SPEC_NAME_RE" || continue
  spec_file[${name:0:5}]="$f"
done
for spec in "${!spec_file[@]}"; do
  spec_count=$((spec_count + 1))
  [ -n "${spec_has_active[$spec]:-}" ] || err "${spec_file[$spec]}: $spec: spec has no active AC"
done

declare -A test_has=()
while IFS=$'\t' read -r file spec ac; do
  key="$spec $ac"
  test_has[$key]=1
  if [ -z "${spec_file[$spec]:-}" ]; then
    err "$file: $key: test names an unknown spec"
  elif [ -z "${ac_known[$key]:-}" ]; then
    err "$file: $key: test names an AC that its spec does not list"
  fi
done <"$tmp/tests.tsv"

for key in "${!ac_active[@]}"; do
  [ -n "${test_has[$key]:-}" ] || err "${ac_active[$key]}: $key: active AC has no test"
done

# --- removal check: ids must not vanish -----------------------------------------
# The reference is the merge request target branch or, in a branch pipeline, the commit before the push.
ref=""
ref_label=""
skip_msg=""
zeros="0000000000000000000000000000000000000000"
if [ -n "${CI_MERGE_REQUEST_TARGET_BRANCH_NAME:-}" ]; then
  ref="origin/$CI_MERGE_REQUEST_TARGET_BRANCH_NAME"
  ref_label="$ref"
  if ! git rev-parse --verify --quiet "$ref^{commit}" >/dev/null; then
    err "git: $ref: target branch not available, cannot run the removal check"
    ref=""
  fi
elif [ -n "${CI_COMMIT_BEFORE_SHA:-}" ] && [ "${CI_COMMIT_BEFORE_SHA//0/}" != "" ]; then
  ref="$CI_COMMIT_BEFORE_SHA"
  ref_label="$ref"
  if ! git cat-file -e "$ref^{commit}" 2>/dev/null; then
    # shallow clone (GIT_DEPTH 1): fetch just this one commit
    if ! git fetch --quiet --depth 1 origin "$ref" 2>"$tmp/fetch.log" || ! git cat-file -e "$ref^{commit}" 2>/dev/null; then
      err "git: $ref: commit before the push not available (fetch failed), cannot run the removal check"
      ref=""
    fi
  fi
else
  skip_msg="features: no previous commit, skipping removal check"
fi

if [ -n "$ref" ]; then
  mkdir "$tmp/target"
  # Extract only the relevant files of the reference (the repository is large).
  git -c core.quotePath=false ls-tree -r --name-only "$ref" \
    | grep -E '^(docs/features/F-[^/]*\.md|Backend/.*src/test/.*\.java|Frontend-Server/src/.*\.test\.ts|Frontend/.*\.spec\.ts)$' \
    | grep -Ev '(^|/)(node_modules|target|dist|\.angular)/' >"$tmp/target-files.txt" || true
  if [ -s "$tmp/target-files.txt" ]; then
    mapfile -t target_paths <"$tmp/target-files.txt"
    git archive "$ref" -- "${target_paths[@]}" | tar -x -C "$tmp/target"
  fi
  collect_specs "$tmp/target" 3>/dev/null | sed "s#^$tmp/target/##" >"$tmp/target-specs.tsv"
  collect_test_ids "$tmp/target" >"$tmp/target-tests.tsv"
  declare -A target_withdrawn=()
  while IFS=$'\t' read -r file spec ac status; do
    [ "$status" = "withdrawn" ] && target_withdrawn["$spec $ac"]=1
  done <"$tmp/target-specs.tsv"
  while IFS=$'\t' read -r file spec ac _; do
    key="$spec $ac"
    [ -n "${target_withdrawn[$key]:-}" ] && continue
    if [ -z "${ac_known[$key]:-}" ] && [ -z "${test_has[$key]:-}" ]; then
      err "$file: $key: existed on $ref_label but is gone and not marked withdrawn"
    fi
  done < <(cat "$tmp/target-specs.tsv"; sed "s/\$/$(printf '\t')active/" "$tmp/target-tests.tsv")
elif [ -n "$skip_msg" ]; then
  echo "$skip_msg"
fi

# --- result ---------------------------------------------------------------
if [ "${#errors[@]}" -gt 0 ]; then
  printf '%s\n' "${errors[@]}" | LC_ALL=C sort -u
  echo "features: ${#errors[@]} error(s)"
  exit 1
fi
if [ "$spec_count" -eq 0 ]; then
  echo "features: no specs yet"
else
  echo "features: ok ($spec_count specs, $ac_count ACs)"
fi
