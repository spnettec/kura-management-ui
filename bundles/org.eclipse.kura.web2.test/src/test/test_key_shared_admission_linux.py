#!/usr/bin/env python3
# SPDX-License-Identifier: EPL-2.0
"""Actual UDS/three UIDs/empty capabilities; Main/systemd/native handler explicitly modeled.

New disposable Docker namespace only. No key, publication or service-start write.
"""
import argparse
import ctypes
import errno
import hashlib
import json
import os
from pathlib import Path
import secrets
import select
import socket
import subprocess
import sys
import tempfile

assert sys.platform=='linux' and os.geteuid()==0 and Path('/.dockerenv').is_file()
assert not Path('/etc/kura').exists() and not Path('/var/lib/kura-key-service').exists()
parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--java',type=Path,required=True);parser.add_argument('--classpath',required=True)
options=parser.parse_args();repository=Path(__file__).resolve().parents[3];workspace=repository.parents[1]
native=workspace/'kura/kura/distrib/src/main/resources/unfiltered/pkg/bin';classes=repository/'org.eclipse.kura.web2/target/classes'
work=Path(tempfile.mkdtemp(prefix='kura-shared-admission-'));work.chmod(0o755)
probe=Path(__file__).with_name('resources')/'key-handoff-transport/SharedAdmissionPeerProbe.java'
subprocess.run([str(options.java.with_name('javac')),'--release','11','-cp',str(classes)+':'+options.classpath,'-d',str(work),str(probe)],check=True,capture_output=True)
core_uid=65534;recovery_uid=65533;data=work/'core-data';cold=work/'recovery-data'
for path,uid in ((data,core_uid),(cold,recovery_uid)):path.mkdir(mode=0o700);os.chown(path,uid,uid)
root=work/'root';state=root/'var/lib/kura-key-service';(state/'operations').mkdir(parents=True,mode=0o700)
for path in (root,root/'var',root/'var/lib'):path.chmod(0o755)
state.chmod(0o700)
for name,raw in (('journal.key',secrets.token_bytes(32)),('admission.lock',b''),('sender-admission.lock',b'')):
    path=state/name;path.write_bytes(raw);path.chmod(0o600)
run=Path('/run/kura-key-service');assert not run.exists();run.mkdir(mode=0o755)
listener=socket.socket(socket.AF_UNIX,socket.SOCK_STREAM);listener.bind(str(run/'control.sock'));os.chown(run/'control.sock',0,core_uid);os.chmod(run/'control.sock',0o660);listener.listen(8)
expected=work/'peers.json';ready=work/'ready';stop=work/'stop'

def caps():
    libc=ctypes.CDLL(None,use_errno=True)
    for cap in range(64):
        if libc.prctl(24,cap,0,0,0)!=0 and ctypes.get_errno()!=errno.EINVAL:raise OSError(ctypes.get_errno(),'drop cap')
def user(uid):
    def change():caps();os.setgroups([] if uid==core_uid else [core_uid]);os.setgid(uid);os.setuid(uid)
    return change

worker=r'''
import json,os,socket,sys
from pathlib import Path
from types import SimpleNamespace
sys.path.insert(0,sys.argv[1]);import kura_key_service as service
root,data,cold,expected,ready,stop=map(Path,sys.argv[2:8]);manager=service.Manager(root)
class ModeledMain:
    def __init__(self,manager):pass
    def unit(self,**kw):
        return dict(ActiveState='active',SubState='running',MainPID=str(json.loads(expected.read_bytes())['core']),ControlPID='0',ControlGroup='/system.slice/kura.service',InvocationID='a'*32)
    @staticmethod
    def process_group(pid):return '/system.slice/kura.service'
manager.generation_module=lambda:(SimpleNamespace(Generations=ModeledMain),None)
def recovery_owner(pid,uid):
    service.require(uid==65533 and pid==json.loads(expected.read_bytes())['recovery'] and manager.writer_process(pid)[0]==uid,'FORBIDDEN')
manager.recovery_sender_owner=recovery_owner
dispatches=[];real_handle=manager.handle
def native_model(request,**kwargs):
    if service.sender_mutation(request):
        current=manager.sender_admissions.context.current
        assert current and manager.sender_admissions.load(current['admissionId'])['state']=='INTAKE'
        dispatches.append(request['action'])
        raise service.Failure('BACKUP_REJECTED')
    return real_handle(request,**kwargs)
manager.handle=native_model
def status(pid):
    value={line.split(':',1)[0]:line.split(':',1)[1].strip() for line in Path('/proc/'+str(pid)+'/status').read_text().splitlines() if line.split(':',1)[0] in ('Uid','CapEff','CapBnd','CapAmb','NoNewPrivs')}
    assert value['NoNewPrivs']=='1' and all(value[k]=='0000000000000000' for k in ('CapEff','CapBnd','CapAmb'));return value
root_status=status(os.getpid());assert root_status['Uid']=='0\t0\t0\t0';denied=[]
for private in (data,cold):
    try:list(private.iterdir())
    except PermissionError:denied.append(True)
assert denied==[True,True]
peers={};actions=[]
with socket.socket(fileno=int(sys.argv[8])) as server:
    server.settimeout(.25);ready.write_text('ready');os.chmod(ready,0o644)
    while not stop.exists():
        try:connection=server.accept()[0]
        except TimeoutError:continue
        with connection:
            connection.settimeout(10);pid,uid,gid=service.peer(connection);assert uid in (65534,65533)
            peers[str(uid)]=dict(pid=pid,status=status(pid));request=service.decode(service.read_frame(connection));assert connection.recv(1)==b''
            actions.append(request['action'])
            try:response,descriptor=service.serve_request(manager,request,pid,uid,65534,65533,None);assert descriptor is None
            except service.Failure as error:response=dict(schema=1,error=error.reason)
            service.send_frame(connection,response)
records=manager.sender_admissions.records();assert sorted(v['state'] for v in records)==['INTAKE']+['NOT_ADMITTED']*5
assert not list(manager.operations.iterdir()) and not (manager.state/'startups').exists() and dispatches==['restore']
print(json.dumps(dict(rootStatus=root_status,peers=peers,rootPrivateReadsRefused=denied,actions=actions,admissionStates=[dict(source=v['source'],state=v['state']) for v in records],nativeHandlerModelCalls=1,nativeKeyOperations=0,systemdMainAndNativeHandler='modeled')),flush=True)
'''
receiver=r'''
import json,sys,time,uuid
from pathlib import Path
sys.path.insert(0,sys.argv[1]);import kura_key_recovery as r
deadline=time.monotonic()+8
while not Path(sys.argv[3]).exists():
    assert time.monotonic()<deadline;time.sleep(.01)
journal=r.Journal(Path(sys.argv[2]));client=r.RootClient();sender=r.SenderAdmission(client,journal)
def request(identity):return dict(schema=1,action='restore',operationId=identity,expectedKeySha256='1'*64,backup=dict(format=r.protocol.FORMAT,operationId=str(uuid.uuid4()),encrypted='YQ=='),passphrase='synthetic-receiver-only')
callbacks=[];first=str(uuid.uuid4());value=request(first)
try:sender.submit('restore',first,value,lambda:callbacks.append('unexpected'))
except r.protocol.Failure:pass
assert callbacks==[] and not list(journal.operations.iterdir())
print('RECOVERY_BLOCKED',flush=True);assert sys.stdin.readline().strip()=='FORWARD'
# New receiver-only metadata check: native authority/decryption are still explicit models.
abandoned=str(uuid.uuid4());abandoned_request=request(abandoned)
def before_private_intent():raise OSError('modeled interruption before private key intent')
try:sender.submit('restore',abandoned,abandoned_request,before_private_intent)
except OSError:pass
assert sender.view('restore',abandoned)['phase']=='RESERVED' and not list(journal.operations.iterdir())
closed=sender.close('restore',abandoned);assert closed['phase']=='NOT_ADMITTED' and closed['closed']
assert sender.load('restore',abandoned)[2] and not list(journal.operations.iterdir())
try:sender.submit('restore',abandoned,abandoned_request,lambda:callbacks.append('late-closed'))
except r.protocol.Failure:pass
assert callbacks==[]
# New private startup branch: close only a confirmed original Root reservation.
# This exercises production metadata/UID handling, without backup decryption authorization.
startup=str(uuid.uuid4());restore=str(uuid.uuid4())
start_request=dict(schema=1,action='core-start',operationId=startup,restoreOperationId=restore,expectedKeySha256='1'*64)
start_intent=dict(schema=1,operationId=startup,restoreOperationId=restore,expectedKeySha256='1'*64)
start_path=journal.starts/(startup+'.json')
def before_start_command():
    journal.write_new(start_path,start_intent);raise OSError('modeled interruption after private startup intent')
try:sender.submit('start',startup,start_request,before_start_command)
except OSError:pass
before=start_path.read_bytes();metadata=start_path.stat()
assert sender.view('start',startup)['phase']=='RESERVED'
assert sender.close('start',startup)['closed']
assert r.Controller(client,journal,sender).active_start_records()==[]
assert start_path.read_bytes()==before and start_path.stat()==metadata
try:sender.submit('start',startup,start_request,lambda:callbacks.append('late-start'))
except r.protocol.Failure:pass
assert callbacks==[]
identity=str(uuid.uuid4());value=request(identity)
def forward():
    callbacks.append('forward');journal.admit(dict(schema=1,operationId=identity,expectedKeySha256='1'*64,backupSha256='2'*64))
    response=client(value);assert response==dict(schema=1,error='BACKUP_REJECTED');raise OSError('modeled native outcome not recorded')
try:sender.submit('restore',identity,value,forward)
except OSError:pass
assert callbacks==['forward'];print('RECOVERY_INTAKE_UNKNOWN',flush=True);assert sys.stdin.readline().strip()=='DUPLICATE'
try:sender.submit('restore',identity,value,lambda:callbacks.append('duplicate'))
except r.protocol.Failure:pass
assert callbacks==['forward'];print('RECOVERY_QUERY_ONLY',flush=True)
'''
process=subprocess.Popen([sys.executable,'-B','-c',worker,str(native),str(root),str(data),str(cold),str(expected),str(ready),str(stop),str(listener.fileno())],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,preexec_fn=caps,pass_fds=(listener.fileno(),));listener.close()
children=[]
def line(child,expected_line):
    assert select.select([child.stdout],[],[],15)[0],'child output timeout'
    value=child.stdout.readline().strip()
    if value!=expected_line:
        if process.poll() is not None:sys.stderr.write(process.communicate()[1])
        if child.poll() is not None:sys.stderr.write(child.stderr.read())
    assert value==expected_line,(value,expected_line)
try:
    classpath=str(work)+':'+str(classes)+':'+options.classpath
    main=subprocess.Popen([str(options.java),'-cp',classpath,'org.eclipse.kura.web.server.keybackup.SharedAdmissionPeerProbe',str(data),str(work/'core-ready')],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,preexec_fn=user(core_uid));children.append(main)
    expected.write_text(json.dumps(dict(core=main.pid,recovery=0)));expected.chmod(0o600);(work/'core-ready').touch();line(main,'CORE_RESERVED')
    cold_process=subprocess.Popen([sys.executable,'-B','-c',receiver,str(native),str(cold),str(work/'cold-ready')],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,preexec_fn=user(recovery_uid));children.append(cold_process)
    expected.write_text(json.dumps(dict(core=main.pid,recovery=cold_process.pid)));(work/'cold-ready').touch();line(cold_process,'RECOVERY_BLOCKED')
    assert any(json.loads(p.read_bytes())['state']=='NOT_ADMITTED' for p in (state/'sender-admissions').iterdir())
    main.stdin.write('CLOSE\n');main.stdin.flush();line(main,'CORE_CLOSED')
    cold_process.stdin.write('FORWARD\n');cold_process.stdin.flush();line(cold_process,'RECOVERY_INTAKE_UNKNOWN')
    main.stdin.write('TRY\n');main.stdin.flush();line(main,'CORE_BLOCKED_AFTER_INTAKE')
    cold_process.stdin.write('DUPLICATE\n');cold_process.stdin.flush();line(cold_process,'RECOVERY_QUERY_ONLY')
    main.stdin.write('END\n');main.stdin.flush()
    for child in children:
        child.stdin.close();child.stdin=None;child.wait(timeout=5);assert child.returncode==0,child.stderr.read()
    stop.touch();out,error=process.communicate(timeout=5);assert process.returncode==0,(out,error);result=json.loads(out)
    result.update(actualInstalledMainAcceptance=False,remoteUnknownRedispatched=False,
        receiverOriginalReservedReadAndClosedReceipt=True,receiverControllerBackupAuthorizationInThisNativeRun=False,
        receiverPrivateStartupIntentClosedAndRetained=True,receiverClosedStartupAdmissionReleasedReadOnly=True,
        testedNativeSourceSha256={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in (native/'kura_key_service.py',native/'kura_key_service_lifecycle.py',native/'kura_key_recovery.py')},
        testedInputClassSha256={str(p.relative_to(classes)):hashlib.sha256(p.read_bytes()).hexdigest() for p in classes.rglob('*.class') if any(n in p.name for n in ('GatewayKeySenderAdmission','GatewayKeySenderNamespace','GatewayKeyRootTransport','GatewayKeyClient','GatewayKeyWorkflowAdmission','GatewayKeyNoDispatchJournal','GwtGatewayKeyAdmission'))})
    print(json.dumps(result))
finally:
    for child in children:
        if child.poll() is None:
            try:child.kill()
            except PermissionError:pass
        if child.poll() is not None:child.communicate()
    if process.poll() is None:
        stop.touch()
        try:unused,diagnostic=process.communicate(timeout=3)
        except subprocess.TimeoutExpired:process.kill();unused,diagnostic=process.communicate()
    else:unused,diagnostic=process.communicate()
    if diagnostic:sys.stderr.write(diagnostic)
