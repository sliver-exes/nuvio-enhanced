#!/usr/bin/env bash

set -euo pipefail
# A failing command inside $(...) must stop the script too.
shopt -s inherit_errexit

from_ref=""
to_ref="HEAD"
repository="${GITHUB_REPOSITORY:-}"
offline=false
exclude_commits="${RELEASE_NOTES_EXCLUDE_COMMITS:-}"
exclude_refs=()
upstream_ref=""
upstream_repository=""

usage() {
    echo "Usage: $0 --from <commit> [--to <commit>] [--repository <owner/repo>] [--exclude <hashes>] [--exclude-ref <ref>]... [--offline]" >&2
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --from)
            from_ref="${2:-}"
            shift 2
            ;;
        --to)
            to_ref="${2:-}"
            shift 2
            ;;
        --repository)
            repository="${2:-}"
            shift 2
            ;;
        --exclude)
            exclude_commits="${exclude_commits} ${2:-}"
            shift 2
            ;;
        --exclude-ref)
            exclude_refs+=("^${2:-}")
            shift 2
            ;;
        --upstream-ref)
            upstream_ref="${2:-}"
            shift 2
            ;;
        --upstream-repository)
            upstream_repository="${2:-}"
            shift 2
            ;;
        --offline)
            offline=true
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            usage
            exit 1
            ;;
    esac
done

if [[ -z "$from_ref" ]]; then
    usage
    exit 1
fi

git cat-file -e "${from_ref}^{commit}" || {
    echo "Unknown starting commit: ${from_ref}" >&2
    exit 1
}
git cat-file -e "${to_ref}^{commit}" || {
    echo "Unknown ending commit: ${to_ref}" >&2
    exit 1
}

is_excluded_hash() {
    local commit="$1"
    local excluded
    for excluded in ${exclude_commits//,/ }; do
        [[ -n "$excluded" ]] || continue
        if [[ "$commit" == "$excluded"* ]]; then
            return 0
        fi
    done
    return 1
}

is_release_note() {
    local subject_lower
    local version_bump_pattern='^(bump([[:space:]].*)?version|version[[:space:]]+bump)([[:space:]].*)?$'
    local cleanup_pattern='^cleanup([[:space:][:punct:]].*)?$'
    local conventional_noise_pattern='^(build|chore|ci|docs|style|test)(\([^)]*\))?:'
    subject_lower="$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')"

    [[ "$subject_lower" != *"[skip release notes]"* ]] || return 1
    [[ ! "$subject_lower" =~ $version_bump_pattern ]] || return 1
    [[ ! "$subject_lower" =~ $cleanup_pattern ]] || return 1
    [[ ! "$subject_lower" =~ $conventional_noise_pattern ]] || return 1
    return 0
}

# gh api that treats only "commit unknown to GitHub" (HTTP 404/422) as an empty answer; every other failure prints
# the raw gh error and returns non-zero, which stops the script at the calling assignment.
gh_lookup() {
    local out
    if out="$(gh api "$@" 2>&1)"; then
        printf '%s' "$out"
        return 0
    fi
    case "$out" in
        *"HTTP 404"*|*"HTTP 422"*) return 0 ;;
    esac
    echo "gh api $1 failed: $out" >&2
    return 1
}

resolve_username() {
    local commit="$1"
    local author_name="$2"
    local author_email="$3"
    local username=""

    if [[ "$author_email" =~ ^[0-9]+\+([^@]+)@users\.noreply\.github\.com$ ]]; then
        username="${BASH_REMATCH[1]}"
    elif [[ "$author_email" =~ ^([^@]+)@users\.noreply\.github\.com$ ]]; then
        username="${BASH_REMATCH[1]}"
    elif [[ "$offline" == false && -n "$repository" && -n "${GH_TOKEN:-}" ]] && command -v gh >/dev/null 2>&1; then
        username="$(gh_lookup "repos/${repository}/commits/${commit}" --jq '.author.login // empty')"
        if [[ -z "$username" ]]; then
            username="$(gh_lookup "repos/${repository}/commits/${commit}/pulls" \
                -H 'Accept: application/vnd.github+json' --jq '.[0].user.login // empty')"
        fi
    fi

    if [[ -z "$username" ]]; then
        username="$(printf '%s' "$author_name" | tr -cd '[:alnum:]_-')"
    fi
    printf '%s' "${username:-unknown}"
}

resolve_pull_request() {
    local commit="$1"
    local repository="${2:-$repository}"

    if [[ "$offline" == true || -z "$repository" || -z "${GH_TOKEN:-}" ]] || ! command -v gh >/dev/null 2>&1; then
        return
    fi

    gh_lookup "repos/${repository}/commits/${commit}/pulls" \
        -H 'Accept: application/vnd.github+json' \
        --jq '[.[] | select(.merged_at != null)][0] | if . == null then empty else [.number, .title, (.user.login // "unknown")] | @tsv end'
}

seen_subjects=$'\n'
seen_pull_requests=$'\n'
separator=$'\x1f'

emit_notes() {
    local notes_repository="$1"
    shift
    while IFS="$separator" read -r commit short_hash subject author_name author_email; do
    [[ -n "$commit" ]] || continue
    is_excluded_hash "$commit" && continue

    pull_request="$(resolve_pull_request "$commit" "$notes_repository")"
    if [[ -n "$pull_request" ]]; then
        pull_request_number=""
        pull_request_title=""
        pull_request_username=""
        IFS=$'\t' read -r pull_request_number pull_request_title pull_request_username <<< "$pull_request"
        if [[ -n "$pull_request_number" ]]; then
            [[ "$seen_pull_requests" != *$'\n'"$pull_request_number"$'\n'* ]] || continue
            seen_pull_requests+="${pull_request_number}"$'\n'
            is_release_note "$pull_request_title" || continue
            display_pull_request_title="$(printf '%s' "$pull_request_title" | sed -E 's/[[:space:]]+$//')"
            printf -- '- [%s (#%s)](https://github.com/%s/pull/%s) @%s  \n' \
                "$display_pull_request_title" \
                "$pull_request_number" \
                "$notes_repository" \
                "$pull_request_number" \
                "${pull_request_username:-unknown}"
            continue
        fi
    fi

    is_release_note "$subject" || continue

    normalized_subject="$(printf '%s' "$subject" | tr '[:upper:]' '[:lower:]' | sed -E 's/[[:space:]]+/ /g; s/[[:space:].]+$//')"
    [[ "$seen_subjects" != *$'\n'"$normalized_subject"$'\n'* ]] || continue
    seen_subjects+="${normalized_subject}"$'\n'

    display_subject="$(printf '%s' "$subject" | sed -E 's/[[:space:]]+$//; s/\.$//')"
    username="$(resolve_username "$commit" "$author_name" "$author_email")"
    printf -- '- %s %s @%s  \n' "$short_hash" "$display_subject" "$username"
done < <(
        git log "$@" --no-merges \
            --format="%H${separator}%h${separator}%s${separator}%an${separator}%ae"
    )
}

upstream_args=()
upstream_base=""
if [[ -n "$upstream_ref" ]] && git cat-file -e "${upstream_ref}^{commit}"; then
    upstream_args=("^${upstream_ref}")
    # merge-base exits 1 when there is no common ancestor; any other status is a real failure.
    upstream_base="$(git merge-base "$to_ref" "$upstream_ref" || test $? -eq 1)"
fi

fork_notes="$(emit_notes "$repository" "${from_ref}..${to_ref}" ${exclude_refs[@]+"${exclude_refs[@]}"} ${upstream_args[@]+"${upstream_args[@]}"})"
upstream_notes=""
if [[ -n "$upstream_base" ]]; then
    upstream_notes="$(emit_notes "${upstream_repository:-$repository}" "$upstream_base" "^${from_ref}")"
fi

if [[ -n "$upstream_notes" ]]; then
    if [[ -n "$fork_notes" ]]; then
        printf '### Nuvio Enhanced\n\n%s\n\n' "$fork_notes"
    fi
    printf '### Upstream (%s)\n\n%s\n' "${upstream_repository:-upstream}" "$upstream_notes"
elif [[ -n "$fork_notes" ]]; then
    printf '%s\n' "$fork_notes"
fi
