#!/bin/sh
# SPDX-License-Identifier: EPL-2.0
set -eu
cd "$(dirname "$0")"
repo=${KURA_MAVEN_REPO:-"$HOME/.m2/repository"}
if [ "${WITH_REACT_DEB:-0}" = 1 ]; then
    case "${KURA_UI_MODE:-react}" in
        react) set -- "$@" -Dkura.ui.reactOnly=true ;;
        dual) set -- "$@" -Pweb2-compat ;;
        web2) set -- "$@" -Dkura.ui.reactOnly=false ;;
        *) echo 'KURA_UI_MODE must be react, dual or web2' >&2; exit 2 ;;
    esac
    "${MVN:-mvn}" -B -Dmaven.repo.local="$repo" -f ../../pom.xml "$@" clean install
    set -- ../../distrib/target/deb/kura-management-ui_*.deb
    [ "$#" -eq 1 ] && [ -f "$1" ] || { echo 'Expected a single management UI deb' >&2; exit 1; }
    exec python3 ../../distrib/src/test/verify_console_deb.py --mode "${KURA_UI_MODE:-react}" "$1"
fi
exec "${MVN:-mvn}" -B -Dmaven.repo.local="$repo" "$@" clean install
