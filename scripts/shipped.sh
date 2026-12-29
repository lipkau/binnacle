# shellcheck shell=bash
# Sourced by the release scripts: which files end up in an app.

# shipped_paths <app folder>: sets `shipped` to the git pathspec of everything that decides what is in the app's APK.
# It names what to leave out, so a new kind of file causes a build too many rather than a change that is never offered.
shipped_paths() {
  shipped=("$1" shared probe/build.sh probe/compile.sh probe/tools.sh
    ':(exclude)*.md' ':(exclude)*/test/*' ':(exclude)*/screenshots/*' ':(exclude)*/usb-stick/*' ':(exclude)*/release.sh')
}

# source_id <repository> <commit> <app folder>: a checksum of those files. Two commits with the same one build the same app.
source_id() {
  local shipped
  shipped_paths "$3"
  # Compared with git's empty tree, because `git ls-tree` can't leave paths out.
  git -C "$1" diff-tree -r --no-abbrev 4b825dc642cb6eb9a060e54bf8d69288fbee4904 "$2" -- "${shipped[@]}" | sha256sum | cut -d' ' -f1
}
