#!/usr/bin/env python3
# SPDX-License-Identifier: EPL-2.0
"""Test the production ServicesUi with a local in-memory provider in both languages.

Build the dual or Web2 distribution first, then run this script from its checkout.
Use --console for the management-console Git root, with frontend/react npm ci done.
No gateway, credentials, running console or external web content is needed.
"""
import argparse
import functools
import http.server
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--console", required=True, type=Path)
    parser.add_argument("--maven-repo", required=True, type=Path)
    parser.add_argument("--java-home", required=True, type=Path)
    parser.add_argument("--channel", default=os.environ.get("KURA_BROWSER_CHANNEL", "chrome"))
    args = parser.parse_args()
    browser = Path(__file__).resolve().parent
    test = browser.parents[1]
    web = test.parent / "org.eclipse.kura.web2"
    source = browser / "configuration"
    react = args.console.resolve() / "frontend/react"
    playwright = react / "node_modules/.bin/playwright"
    java = args.java_home.resolve() / "bin/java"
    generated = web / "target/generated-sources/gwt"
    if not (generated.is_dir() and (web / "target/classes").is_dir()):
        parser.error("Build kura-management-ui with KURA_UI_MODE=dual or web2 first.")
    if not (args.maven_repo.is_dir() and java.is_file() and playwright.is_file()):
        parser.error("Check the Maven repository, JDK and React Playwright installation.")
    version = ET.parse(test.parent / "pom.xml").findtext(".//{*}properties/{*}gwt.version")
    if not version:
        parser.error("No gwt.version in bundles/pom.xml.")
    env = dict(os.environ, JAVA_HOME=str(args.java_home.resolve()))
    mvn = [env.get("MVN", "mvn"), "-o", "-B", "-Dmaven.repo.local=" + str(args.maven_repo.resolve())]

    with tempfile.TemporaryDirectory(prefix="kura-services-ui-") as directory:
        root = Path(directory)
        site = root / "site"
        site.mkdir()
        (site / "index.html").write_bytes((source / "index.html").read_bytes())
        compiler = root / "pom.xml"
        compiler.write_text(
            '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>'
            '<groupId>fixture</groupId><artifactId>configuration-browser</artifactId><version>1</version>'
            '<dependencies><dependency><groupId>org.gwtproject</groupId><artifactId>gwt-dev</artifactId>'
            f'<version>{version}</version></dependency></dependencies></project>', encoding="utf-8")
        paths = [source, web / "src/main/java", web / "src/main/resources", generated, web / "target/classes"]
        for pom, name in [(test / "pom.xml", "dependencies"), (compiler, "compiler")]:
            output = root / name
            subprocess.run([*mvn, "-f", pom, "dependency:build-classpath",
                            "-Dmdep.includeScope=test", "-Dmdep.outputFile=" + str(output)],
                           env=env, cwd=root, check=True)
            paths.extend(Path(p) for p in output.read_text().strip().split(os.pathsep))
        cp = os.pathsep.join(map(str, dict.fromkeys(paths)))
        subprocess.run([java, "-Xmx1200m", "-cp", cp, "com.google.gwt.dev.Compiler", "-localWorkers", "1",
                        "-sourceLevel", "11", "-draftCompile", "-war", site, "org.eclipse.kura.web.configfixture"],
                       env=env, cwd=root, check=True)
        config = root / "fixture.config.cjs"
        options = {
            "testDir": str(react / "tests"), "testMatch": "**/gwt-configuration-concurrency.spec.ts",
            "workers": 1, "reporter": "list", "outputDir": str(root / "results"),
            "use": {"channel": args.channel} if args.channel else {},
        }
        config.write_text("module.exports = " + json.dumps(options), encoding="utf-8")
        handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=site)
        with http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
            env["KURA_GWT_CONFIGURATION_FIXTURE_URL"] = f"http://127.0.0.1:{server.server_port}"
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                subprocess.run([playwright, "test", "--config", config], cwd=react, env=env, check=True)
            finally:
                server.shutdown()
                thread.join()


if __name__ == "__main__":
    main()
