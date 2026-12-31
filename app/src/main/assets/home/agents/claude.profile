# Claude Code as shell functions: `claude` and `claude_exec`. Sourced, not run.
#
# Do not edit: the app rewrites this file on every install. Which agent a tab
# runs, and with what, is agent.sh's to say; another agent is another profile
# in this directory that defines a function of its own.
#
# ~/.bashrc sources every *.profile here, so the tab's bash has the functions,
# and so does the Bash tool: Claude Code's shell snapshot sources ~/.bashrc and
# keeps the functions it defines. The snapshot keeps functions and not
# variables, so each function reads the environment when it runs and sets
# nothing at the top level. Both run under /system/bin/sh (mksh) and bash.
#
# The binary is ~/.local/bin/claude, which is where Claude Code's own installer
# and its updater keep it. It is musl and asks for a loader at /lib, which
# Android does not have, so the loader runs as a program, with the binary as its
# first argument. On x86_64 the tracer goes in front: Android's seccomp
# allowlist covers only the *at syscalls bionic uses, and the binary calls the
# legacy ones where the ABI still has them. aarch64 never had them, so
# HARNESS_SHIM is empty there.
#
# Claude Code reads its own executable as the loader, and runs that under a
# tool's name (`exec -a ugrep`, `rg`, `bfs`) or with its own flags and no
# program in front. HARNESS_LOADER_PROGRAM names the program for those runs:
# the loader loads it and passes every argument and argv[0] through. Run by a
# path with that same program first, as here, the loader takes it as the
# program, so this invocation also suits a loader without that rule.
#
# Cross-session messaging binds a socket. Left to choose its own directory,
# Claude Code accepts one only if every directory above it is private or sticky
# and owned by the user or root, which nothing under /data/data is: /data/data
# itself is system's. Given a path, it checks only the socket's own directory.

# Becomes Claude Code: the calling shell is replaced, and its pid is Claude
# Code's (the tracer's on x86_64). For a script whose pid is reported or
# signalled, as headless.sh's is.
claude_exec() {
    # A shell that runs this carries the wrapper's preload, which is bionic and
    # cannot relocate against Claude Code's musl.
    unset LD_PRELOAD

    # The symlink rather than the file it names, so a start after an update
    # runs the update, and a version the updater removes is never named.
    export HARNESS_LOADER_PROGRAM="$HOME/.local/bin/claude"

    # One socket per start, named for the pid that becomes Claude Code, which
    # no other running start shares; a file already at that path is a crashed
    # start's, and goes. The shell opens /proc/self for the redirection itself,
    # so the pid read is its own. The directory is made private whoever made it.
    harness_sockets="${TMPDIR:-$HOME}/cc-socks"
    mkdir -p "$harness_sockets"
    chmod 700 "$harness_sockets"
    read -r harness_pid harness_rest < /proc/self/stat
    harness_socket="$harness_sockets/$harness_pid.sock"
    rm -f "$harness_socket"
    # A start that was killed leaves its socket; one named for a pid that no
    # longer runs is removed here.
    for harness_old in "$harness_sockets"/*.sock; do
        harness_old_pid=${harness_old##*/}
        [ -e "/proc/${harness_old_pid%.sock}" ] || rm -f "$harness_old"
    done

    if [ -n "$HARNESS_SHIM" ]; then
        exec "$HARNESS_SHIM" "$HARNESS_LOADER" "$HARNESS_LOADER_PROGRAM" \
            --messaging-socket-path "$harness_socket" "$@"
    fi
    exec "$HARNESS_LOADER" "$HARNESS_LOADER_PROGRAM" \
        --messaging-socket-path "$harness_socket" "$@"
}

# Runs Claude Code as a child and returns its status. The exec happens in a
# subshell, so an interactive shell that calls this outlives it.
claude() {
    (claude_exec "$@")
}
