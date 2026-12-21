#!/usr/bin/env python3
"""Build from current source, then test the production widget over fixture TLS and actual GWT RPC.

All Root replies, the human session and key bytes are synthetic. No gateway or native Root write.
Requires the workspace's existing Maven cache and console/frontend Playwright installation.
"""
from pathlib import Path
import argparse
import fcntl
import os
import shutil
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--java-home', type=Path, required=True)
parser.add_argument('--maven-repo', type=Path, required=True)
parser.add_argument('--playwright-package', type=Path)
args = parser.parse_args()
repo = Path(__file__).resolve().parents[4]
test = repo / 'bundles/org.eclipse.kura.web2.test'
ui = repo / 'bundles/org.eclipse.kura.web2'
work = test / 'target/generation-ui-browser'
work.mkdir(mode=0o700, parents=True, exist_ok=True)
guard = (work / '.build.lock').open('a')
fcntl.flock(guard, fcntl.LOCK_EX | fcntl.LOCK_NB)
java = args.java_home.resolve() / 'bin'
assert args.maven_repo.is_absolute() and (java / 'java').is_file()
env = dict(os.environ, JAVA_HOME=str(args.java_home.resolve()))
playwright = (args.playwright_package or repo.parent / 'kura-management-console/frontend/react/package.json').resolve()
assert playwright.is_file(), 'An existing Playwright package.json is required; no packages are downloaded.'

def run(command, name, cwd=repo):
    with (work / name).open('w') as log:
        result = subprocess.run([str(item) for item in command], cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT)
    if result.returncode:
        print((work / name).read_text(errors='replace')[-6000:], flush=True)
        raise SystemExit(result.returncode)

mvn = [shutil.which('mvn'), '-o', '-B', '-Dmaven.repo.local=' + str(args.maven_repo)]
run([*mvn, '-f', 'bundles/pom.xml', '-Dkura.ui.reactOnly=false', '-pl', 'org.eclipse.kura.web2,org.eclipse.kura.web2.test', '-am',
     '-Dgwt.skipCompilation=true', '-Dtest=GatewayKeyGeneration*Test,GwtGatewayKeyGenerationServiceTest,GatewayKeyHandoff*Test,GwtGatewayKeyHandoffServiceTest,GatewayKeyProtocolTest,GatewayKeyClientTest,GatewayKeyJournalTest,GwtGatewayKeyServiceTest,GatewayKeyKernelLockTest,GatewayKeyWorkflowAdmissionTest,GatewayKeyNoDispatch*Test',
     '-Dsurefire.failIfNoSpecifiedTests=false', 'test'], 'unit.log')
run([*mvn, '-f', ui / 'pom.xml', 'gwt:i18n'], 'messages.log')
run([*mvn, '-f', test / 'pom.xml', 'dependency:build-classpath', '-Dmdep.includeScope=test',
     '-Dmdep.outputFile=' + str(work / 'dependencies.txt')], 'dependencies.log')
compiler_pom = work / 'compiler-pom.xml'
compiler_pom.write_text('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>'
                        '<groupId>fixture</groupId><artifactId>generation-browser-compiler</artifactId><version>1</version>'
                        '<dependencies><dependency><groupId>org.gwtproject</groupId><artifactId>gwt-dev</artifactId>'
                        '<version>2.12.2</version></dependency></dependencies></project>')
run([*mvn, '-f', compiler_pom, 'dependency:build-classpath', '-Dmdep.outputFile=' + str(work / 'compiler-dependencies.txt')], 'compiler-dependencies.log')
classes = work / 'classes'; classes.mkdir(exist_ok=True)
cp = ':'.join(dict.fromkeys([str(classes), str(ui / 'target/classes'), str(test / 'target/test-classes'),
                             *(work / 'dependencies.txt').read_text().strip().split(':')]))
(work / 'server-classpath.txt').write_text(cp)
run([java / 'javac', '--release', '21', '-cp', cp, '-d', classes, test / 'src/browser/GenerationUiFixtureServer.java'], 'server-compile.log')
compiler = ':'.join(dict.fromkeys([str(test / 'src/browser'), str(ui / 'src/main/java'), str(ui / 'src/main/resources'),
                                   str(ui / 'target/generated-sources/gwt'), *cp.split(':'),
                                   *(work / 'compiler-dependencies.txt').read_text().strip().split(':')]))
run([java / 'java', '-Xmx1024m', '-cp', compiler, 'com.google.gwt.dev.Compiler', '-localWorkers', '1', '-sourceLevel', '11',
     '-draftCompile', '-style', 'PRETTY', '-war', work / 'web', 'org.eclipse.kura.web.generationfixture'], 'widget-compile.log')
if not (work / 'tls.p12').exists():
    run([java / 'keytool', '-genkeypair', '-alias', 'fixture', '-keyalg', 'EC', '-groupname', 'secp256r1', '-dname', 'CN=localhost',
         '-ext', 'SAN=IP:127.0.0.1,DNS:localhost', '-validity', '2', '-storetype', 'PKCS12', '-storepass', 'fixture-only',
         '-keypass', 'fixture-only', '-keystore', work / 'tls.p12'], 'fixture-certificate.log')
    (work / 'tls.p12').chmod(0o600)
(work / 'state').mkdir(mode=0o700, exist_ok=True)
run([shutil.which('node'), test / 'src/browser/test_generation_browser.mjs', work, java / 'java', playwright], 'browser.log')
print((work / 'browser.log').read_text(), end='')
