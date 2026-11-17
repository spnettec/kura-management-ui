#!/usr/bin/env python3
"""Compile the current production widget and exercise isolated TLS/GWT RPC CSR outcomes.

Use a fresh production build from this session with identical production source.
No native gateway, original scene, customer key or enrollment request is accessed.
"""
import argparse,hashlib,json,os,shutil,subprocess
from pathlib import Path

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--java-home',type=Path,required=True)
parser.add_argument('--maven-repo',type=Path,required=True)
parser.add_argument('--production-tree',type=Path,required=True)
parser.add_argument('--work',type=Path,required=True)
parser.add_argument('--playwright-package',type=Path,required=True)
args=parser.parse_args()
repo=Path(__file__).resolve().parents[4];test=repo/'bundles/org.eclipse.kura.web2.test'
production=args.production_tree.resolve();ui=production/'bundles/org.eclipse.kura.web2';work=args.work.resolve()
work.mkdir(mode=0o700,parents=True);(work/'state').mkdir(mode=0o700)
assert args.maven_repo.is_absolute() and args.playwright_package.is_file()
paths=subprocess.check_output(['git','ls-files','-z','bundles/org.eclipse.kura.web2'],cwd=repo).decode().split('\0')
for name in filter(None,paths):
    assert hashlib.sha256((repo/name).read_bytes()).digest()==hashlib.sha256((production/name).read_bytes()).digest(),name
artifact=ui/'target/org.eclipse.kura.web2-3.0.0-SNAPSHOT.jar'
cached=args.maven_repo/'org/eclipse/kura/org.eclipse.kura.web2/3.0.0-SNAPSHOT/org.eclipse.kura.web2-3.0.0-SNAPSHOT.jar'
assert artifact.is_file() and hashlib.sha256(artifact.read_bytes()).digest()==hashlib.sha256(cached.read_bytes()).digest()
java=args.java_home.resolve()/'bin';env={**os.environ,'JAVA_HOME':str(args.java_home.resolve())}
mvn=[shutil.which('mvn'),'-o','-B','-Dmaven.repo.local='+str(args.maven_repo)]
def run(argv,name,cwd=repo):
    with (work/(name+'.intent.json')).open('x') as f:json.dump({'argv':[str(x) for x in argv],'cwd':str(cwd)},f,indent=2);f.write('\n')
    with (work/(name+'.log')).open('x') as f:r=subprocess.run([str(x) for x in argv],cwd=cwd,env=env,stdout=f,stderr=subprocess.STDOUT)
    with (work/(name+'.return.json')).open('x') as f:json.dump({'returnCode':r.returncode},f);f.write('\n')
    if r.returncode:
        print((work/(name+'.log')).read_text()[-7000:],flush=True);raise SystemExit(r.returncode)
run([*mvn,'-f',production/'bundles/org.eclipse.kura.web2.test/pom.xml','dependency:build-classpath','-Dmdep.includeScope=test','-Dmdep.outputFile='+str(work/'dependencies.txt')],'dependencies')
compiler_pom=work/'compiler-pom.xml'
compiler_pom.write_text('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>fixture</groupId><artifactId>csr-browser-compiler</artifactId><version>1</version><dependencies><dependency><groupId>org.gwtproject</groupId><artifactId>gwt-dev</artifactId><version>2.12.2</version></dependency></dependencies></project>')
run([*mvn,'-f',compiler_pom,'dependency:build-classpath','-Dmdep.outputFile='+str(work/'compiler-dependencies.txt')],'compiler-dependencies')
classes=work/'classes';classes.mkdir()
cp=':'.join(dict.fromkeys([str(classes),*(work/'dependencies.txt').read_text().strip().split(':')]))
(work/'server-classpath.txt').write_text(cp)
run([java/'javac','--release','21','-cp',cp,'-d',classes,test/'src/browser/CsrUiFixtureServer.java'],'server-compile')
compiler=':'.join(dict.fromkeys([str(test/'src/browser'),str(ui/'src/main/java'),str(ui/'src/main/resources'),
    str(ui/'target/generated-sources/gwt'),*cp.split(':'),*(work/'compiler-dependencies.txt').read_text().strip().split(':')]))
run([java/'java','-Xmx1024m','-cp',compiler,'com.google.gwt.dev.Compiler','-localWorkers','1','-sourceLevel','11',
     '-draftCompile','-style','PRETTY','-workDir',work/'compiler-work','-war',work/'web','org.eclipse.kura.web.csrfixture'],'widget-compile')
run([java/'keytool','-genkeypair','-alias','fixture','-keyalg','EC','-groupname','secp256r1','-dname','CN=localhost',
    '-ext','SAN=IP:127.0.0.1,DNS:localhost','-validity','2','-storetype','PKCS12','-storepass','fixture-only',
    '-keypass','fixture-only','-keystore',work/'tls.p12'],'fixture-certificate')
(work/'tls.p12').chmod(0o600)
run([shutil.which('node'),test/'src/browser/test_csr_browser.mjs',work,java/'java',args.playwright_package],'browser')
print((work/'browser.log').read_text(),end='')
