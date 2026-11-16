#!/usr/bin/env python3
# SPDX-License-Identifier: EPL-2.0
"""Actual Linux UDS/UIDs/caps, production namespace dispatcher, modeled Main/systemd.

Only namespace metadata and original absence are used. No installed gateway,
data key, crypto worker, accepted mutation, key/start journal or live network.
"""
import argparse
import ctypes
import errno
import hashlib
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import tempfile

assert sys.platform=='linux' and os.geteuid()==0 and Path('/.dockerenv').is_file()
assert not Path('/etc/kura').exists() and not Path('/var/lib/kura-key-service').exists()
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--java',type=Path,required=True);parser.add_argument('--classpath',required=True)
options=parser.parse_args();repository=Path(__file__).resolve().parents[3]
workspace=repository.parents[1];native=workspace/'kura/kura/distrib/src/main/resources/unfiltered/pkg/bin'
classes=repository/'org.eclipse.kura.web2/target/classes';work=Path(tempfile.mkdtemp(prefix='kura-namespace-native-'));work.chmod(0o755)
probe=Path(__file__).with_name('resources')/'key-handoff-transport/NamespacePeerProbe.java'
subprocess.run([str(options.java.with_name('javac')),'--release','11','-cp',str(classes)+':'+options.classpath,'-d',str(work),str(probe)],check=True,capture_output=True)
uid=65534;data=work/'core-data';alternate=work/'other-data'
for path in (data,alternate):path.mkdir(mode=0o700);os.chown(path,uid,uid)
root=work/'root';state=root/'var/lib/kura-key-service';(state/'operations').mkdir(parents=True,mode=0o700)
for path in (root,root/'var',root/'var/lib'):path.chmod(0o755)
state.chmod(0o700)
for name,raw in [('journal.key',secrets.token_bytes(32)),('admission.lock',b'')]:
    path=state/name;path.write_bytes(raw);path.chmod(0o600)
run=Path('/run/kura-key-service');assert not run.exists();run.mkdir(mode=0o755)
listener=socket.socket(socket.AF_UNIX,socket.SOCK_STREAM)
listener.bind(str(run/'control.sock'));os.chown(run/'control.sock',0,uid);os.chmod(run/'control.sock',0o660);listener.listen(4)
expected=work/'main.json';ready=work/'ready';stop=work/'stop'

def caps():
    libc=ctypes.CDLL(None,use_errno=True)
    for cap in range(64):
        if libc.prctl(24,cap,0,0,0)!=0 and ctypes.get_errno()!=errno.EINVAL:raise OSError(ctypes.get_errno(),'drop cap')

def ordinary():
    caps();os.setgroups([]);os.setgid(uid);os.setuid(uid)

worker=r'''
import json,os,socket,sys
from pathlib import Path
from types import SimpleNamespace
sys.path.insert(0,sys.argv[1])
import kura_key_service as service
root,data,expected,ready,stop=map(Path,sys.argv[2:7])
manager=service.Manager(root)
class ModeledMain:
    def __init__(self,manager):pass
    def unit(self,**kw):
        return dict(ActiveState='active',SubState='running',MainPID=str(json.loads(expected.read_bytes())['pid']),
            ControlPID='0',ControlGroup='/system.slice/kura.service',InvocationID='a'*32)
    @staticmethod
    def process_group(pid):return '/system.slice/kura.service'
manager.generation_module=lambda:(SimpleNamespace(Generations=ModeledMain),None)
status={line.split(':',1)[0]:line.split(':',1)[1].strip() for line in Path('/proc/self/status').read_text().splitlines()
    if line.split(':',1)[0] in ('Uid','CapEff','CapBnd','CapAmb','NoNewPrivs')}
assert status['Uid']=='0\t0\t0\t0' and status['NoNewPrivs']=='1',status
assert all(status[k]=='0000000000000000' for k in ('CapEff','CapBnd','CapAmb')),status
denied=False
try:list(data.iterdir())
except PermissionError:denied=True
assert denied,'Root fixture unexpectedly has DAC access to Core data'
peers=[];actions=[];client_status=None
with socket.socket(fileno=int(sys.argv[7])) as server:
    # The bootstrap supplies the socket, as systemd does. The worker gains no CHOWN/FOWNER capability.
    server.settimeout(.25)
    ready.write_text('ready');os.chmod(ready,0o644)
    while not stop.exists():
        try:connection=server.accept()[0]
        except TimeoutError:continue
        with connection:
            connection.settimeout(10);pid,uid,gid=service.peer(connection);assert uid==65534 and gid==65534
            client_status={line.split(':',1)[0]:line.split(':',1)[1].strip() for line in Path('/proc/'+str(pid)+'/status').read_text().splitlines()
                if line.split(':',1)[0] in ('Uid','CapEff','CapBnd','CapAmb','NoNewPrivs')}
            assert client_status['Uid']=='65534\t65534\t65534\t65534' and client_status['NoNewPrivs']=='1'
            assert all(client_status[k]=='0000000000000000' for k in ('CapEff','CapBnd','CapAmb'))
            request=service.decode(service.read_frame(connection));assert connection.recv(1)==b''
            actions.append(request['action']);peers.append(pid)
            try:response,descriptor=service.serve_request(manager,request,pid,uid,65534,65533,None);assert descriptor is None
            except service.Failure as error:response=dict(schema=1,error=error.reason)
            service.send_frame(connection,response)
assert not list(manager.operations.iterdir()) and not (manager.state/'startups').exists()
print(json.dumps(dict(rootStatus=status,actualJavaStatus=client_status,rootCorePrivateReadRefused=denied,peerPids=sorted(set(peers)),actions=actions,
    nativeKeyOperations=0,originalMainAndSystemd='modeled')),flush=True)
'''
process=subprocess.Popen([sys.executable,'-B','-c',worker,str(native),str(root),str(data),str(expected),str(ready),str(stop),str(listener.fileno())],
    stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,preexec_fn=caps,pass_fds=(listener.fileno(),))
listener.close()
classpath=str(work)+':'+str(classes)+':'+options.classpath
java=[str(options.java),'-cp',classpath,'org.eclipse.kura.web.server.keybackup.NamespacePeerProbe',str(data),str(alternate),str(ready)]
try:
    main=subprocess.Popen([*java,'main'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,preexec_fn=ordinary)
    expected.write_text(json.dumps(dict(pid=main.pid)));expected.chmod(0o600)
    out,error=main.communicate(timeout=25)
    if main.returncode!=0:
        stop.touch();worker_out,worker_error=process.communicate(timeout=5);sys.stderr.write(worker_error)
    assert main.returncode==0,(out,error)
    assert out.strip()=='NAMESPACE_NATIVE_METADATA_OK'
    foreign=subprocess.Popen([*java,'foreign'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,preexec_fn=ordinary)
    out,error=foreign.communicate(timeout=15);assert foreign.returncode==0,(out,error)
    assert out.strip()=='FOREIGN_PID_REFUSED'
    stop.touch();out,error=process.communicate(timeout=5);assert process.returncode==0,(out,error)
    result=json.loads(out);assert result['peerPids']==sorted([main.pid,foreign.pid])
    value=json.loads((state/'gwt-sender.json').read_bytes());assert value['dataDirectory']==str(data)
    marker=subprocess.run([sys.executable,'-B','-c','from pathlib import Path;import sys;print(Path(sys.argv[1]).read_text())',str(data/'gateway-key-namespace.json')],
        capture_output=True,text=True,preexec_fn=ordinary,check=True)
    assert value==json.loads(marker.stdout)
    assert len(result['actions'])==13,result['actions']
    result['testedInputClassSha256']={str(p.relative_to(classes)):hashlib.sha256(p.read_bytes()).hexdigest()
        for p in classes.rglob('*.class') if any(name in p.name for name in ('GatewayKeySenderNamespace','GatewayKeyClient','GatewayKeyRootTransport'))}
    result['nativeSourceSha256']={p.name:hashlib.sha256(p.read_bytes()).hexdigest()
        for p in (native/'kura_key_service.py',native/'kura_key_service_lifecycle.py')}
    result.update(checks=['Root zero caps and NNP1','Root cannot read Core-private data','actual Java UID and peer PID',
        'namespace registered without private-data access','original read only after bound frame','old raw mutation refused',
        'altered binding refused','alternate data directory refused','foreign same-UID PID refused'],
        actualInstalledMainAcceptance=False)
    print(json.dumps(result))
finally:
    if process.poll() is None:
        stop.touch()
        try:process.communicate(timeout=3)
        except subprocess.TimeoutExpired:process.kill();process.communicate()
