#!/bin/sh
set -eu
cd "$(dirname "$0")"
repo=${KURA_MAVEN_REPO:-"$HOME/.m2/repository"}/org/eclipse/kura
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
mkdir -p "$dest/classes/OSGI-INF/metatype"
api=org.eclipse.kura.api/3.0.0-SNAPSHOT/org.eclipse.kura.api-3.0.0-SNAPSHOT.jar
cfg=org.eclipse.kura.core.configuration/3.0.0-SNAPSHOT/org.eclipse.kura.core.configuration-3.0.0-SNAPSHOT.jar
javac -proc:none -cp "$repo/$api:$repo/$cfg" -d "$dest/classes" SimulatedDriver.java
cat > "$dest/mf" <<'END'
Manifest-Version: 1.0
Bundle-ManifestVersion: 2
Bundle-SymbolicName: bench.sim.driver
Bundle-Version: 1.0.0
Service-Component: OSGI-INF/driver.xml
Import-Package: org.eclipse.kura.driver,org.eclipse.kura.configuration,
 org.eclipse.kura.type,
 org.eclipse.kura.channel,org.eclipse.kura.channel.listener,
 org.eclipse.kura.configuration.metatype,
 org.eclipse.kura.core.configuration.metatype

END
cat > "$dest/classes/OSGI-INF/driver.xml" <<'END'
<scr:component xmlns:scr="http://www.osgi.org/xmlns/scr/v1.1.0" name="bench.Sim" configuration-policy="require" immediate="true">
 <implementation class="bench.SimulatedDriver"/>
 <property name="service.pid" value="bench.Sim"/>
 <service>
   <provide interface="org.eclipse.kura.driver.Driver"/>
   <provide interface="org.eclipse.kura.configuration.ConfigurableComponent"/>
 </service>
</scr:component>
END
cat > "$dest/classes/OSGI-INF/metatype/bench.Sim.xml" <<'END'
<MetaData xmlns="http://www.osgi.org/xmlns/metatype/v1.2.0">
 <OCD id="bench.Sim" name="Simulated PLC" description="Offline registers">
  <AD id="station" name="Station" type="Integer" required="true" default="1" min="1" max="65535" cardinality="0"/>
  <AD id="location" name="Location" type="String" required="false" default="Line A" cardinality="0"/>
 </OCD>
 <Designate pid="bench.Sim" factoryPid="bench.Sim"><Object ocdref="bench.Sim"/></Designate>
</MetaData>
END
jar cfm "${1:?output jar path}" "$dest/mf" -C "$dest/classes" .
