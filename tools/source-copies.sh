#!/bin/bash
# fdroid build clones a submodule whole when its commit isn't a branch's tip, as git ignores .gitmodules' shallow
# there: glibc's history alone took 1.5 of the release's 3.7 minutes of cloning. This fetches each submodule's commit
# alone, Termux:X11's own submodules too, and has git serve the clones from these copies (url.<copy>.insteadOf in
# <gitconfig>): the same trees, in seconds.
#   tools/source-copies.sh <copies dir> <gitconfig>
set -euo pipefail
cd "$(dirname "$0")/.."
dir=$(mkdir -p "$1" && cd "$1" && pwd)
config=$2

path_of() { echo "$dir/$(printf %s "$1" | shasum -a 256 | cut -c1-16).git"; }

fetch() {
    local url=$1 commit=$2 copy
    copy=$(path_of "$url")
    [ -d "$copy" ] || git init -q --bare "$copy"
    git -C "$copy" cat-file -e "$commit^{commit}" 2>/dev/null ||
        git -C "$copy" fetch -q --depth 1 "$url" "$commit" ||
        git -C "$copy" fetch -q "$url" '+refs/heads/*:refs/heads/*' '+refs/tags/*:refs/tags/*'
}

# main is what a clone checks out.
place() {
    local url=$1 commit=$2 copy
    copy=$(path_of "$url")
    git -C "$copy" update-ref refs/heads/main "$commit"
    git -C "$copy" symbolic-ref HEAD refs/heads/main
    git config --file "$config" "url.file://$copy.insteadOf" "$url"
    echo "$copy"
}

walk() {
    local gitdir=$1 rev=$2 modules key path name i
    local -a urls=() commits=() pids=()
    modules=$(mktemp)
    if git --git-dir="$gitdir" show "$rev:.gitmodules" > "$modules" 2>/dev/null; then
        while read -r key path; do
            name=${key#submodule.} && name=${name%.path}
            urls+=("$(git config --file "$modules" "submodule.$name.url")")
            commits+=("$(git --git-dir="$gitdir" rev-parse "$rev:$path")")
        done < <(git config --file "$modules" --get-regexp '^submodule\..*\.path$')
    fi
    rm -f "$modules"
    for i in "${!urls[@]}"; do fetch "${urls[i]}" "${commits[i]}" & pids+=($!); done
    for i in "${!pids[@]}"; do wait "${pids[i]}" || { echo "Couldn't fetch ${urls[i]} at ${commits[i]}" >&2; exit 1; }; done
    for i in "${!urls[@]}"; do walk "$(place "${urls[i]}" "${commits[i]}")" "${commits[i]}"; done
}

# Since CVE-2022-39253, git clones a submodule from a file:// URL only when allowed to.
git config --file "$config" protocol.file.allow always
walk "$(git rev-parse --absolute-git-dir)" HEAD
