#!/bin/sh
# SPDX-License-Identifier: EPL-2.0
set -eu
repo=${KURA_MAVEN_REPO:-"$HOME/.m2/repository"}
stage=$(mktemp -d)
mkdir -p "$stage/classes"
api="$repo/org/eclipse/kura/org.eclipse.kura.api/3.0.0-SNAPSHOT/org.eclipse.kura.api-3.0.0-SNAPSHOT.jar"
osgi="$repo/org/eclipse/platform/org.eclipse.osgi/3.24.100/org.eclipse.osgi-3.24.100.jar"
wire="$repo/org/osgi/org.osgi.service.wireadmin/1.0.2/org.osgi.service.wireadmin-1.0.2.jar"
javac --release 21 -proc:none -cp "$api:$osgi:$wire" -d "$stage/classes" "$(dirname "$0")/WireActivityFixture.java"
cat > "$stage/manifest" <<'END'
Manifest-Version: 1.0
Bundle-ManifestVersion: 2
Bundle-SymbolicName: bench.sim.activity
Bundle-Version: 1.0.0
Bundle-Activator: bench.WireActivityFixture
Import-Package: org.eclipse.kura.wire,org.osgi.framework,
 org.osgi.service.wireadmin

END
jar cfm "${1:?output jar path}" "$stage/manifest" -C "$stage/classes" .
rm "$stage/classes/bench/WireActivityFixture.class" "$stage/manifest"
rmdir "$stage/classes/bench" "$stage/classes" "$stage"
