#!/usr/bin/env python3
# SPDX-License-Identifier: EPL-2.0
"""Isolated Linux JVM peer/file-lock test. Status and public metadata only; never a native key write.

Requires a disposable root Docker namespace, empty /run and /tmp, JDK21, compiled
UI classes and dependencies mounted read-only. No installed gateway is permitted.
"""
import argparse
import ctypes
import errno
import fcntl
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import ssl
import struct
import subprocess
import sys
import tempfile

assert sys.platform == 'linux' and os.geteuid() == 0 and Path('/.dockerenv').is_file()
assert not Path('/etc/kura').exists() and not Path('/var/lib/kura-key-service').exists(), 'Never use an installed gateway'
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--java',type=Path,required=True)
parser.add_argument('--classpath',required=True)
options=parser.parse_args()
repository=Path(__file__).resolve().parents[3]
classes=repository/'org.eclipse.kura.management.local/target/classes'
probe=Path(__file__).with_name('resources')/'key-handoff-transport/MainPeerProbe.java'
work=Path(tempfile.mkdtemp(prefix='kura-main-peer-'));work.chmod(0o755)
subprocess.run([str(options.java.with_name('javac')),'--release','11','-cp',str(classes)+':'+options.classpath,'-d',str(work),str(probe)],check=True,capture_output=True)
base=Path('/run/kura-key-service');assert not base.exists();base.mkdir(mode=0o755)
socket_path=base/'control.sock';lock_path=base/'workflow-probe.lock';lock_path.touch(mode=0o600)
uid=65534;os.chown(lock_path,0,uid);lock_path.chmod(0o660)
results=[];statuses=[]

def ordinary_user():
    libc=ctypes.CDLL(None,use_errno=True)
    for capability in range(64):
        if libc.prctl(24,capability,0,0,0)!=0 and ctypes.get_errno()!=errno.EINVAL:
            raise OSError(ctypes.get_errno(),'Cannot drop capability bounding set')
    os.setgroups([]);os.setgid(uid);os.setuid(uid)

def execute(client,mode):
    process=subprocess.Popen([str(options.java),'-cp',str(work)+':'+str(classes)+':'+options.classpath,
                              'org.eclipse.kura.management.local.internal.key.MainPeerProbe',client,mode],
                             stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,preexec_fn=ordinary_user)
    return process

def settle(process):
    output,error=process.communicate(timeout=10)
    assert process.returncode==0,(output,error)
    assert output.strip()=='MAIN_PEER_PROBE_OK '+str(process.pid)

def exact(connection,size):
    data=b''
    while len(data)<size:
        part=connection.recv(size-len(data));assert part;data+=part
    return data

class Lock(ctypes.Structure):
    _fields_=[('type',ctypes.c_short),('whence',ctypes.c_short),('start',ctypes.c_longlong),('length',ctypes.c_longlong),('pid',ctypes.c_int)]

def lock_owner():
    fd=os.open(lock_path,os.O_RDWR|os.O_CLOEXEC|os.O_NOFOLLOW)
    try:return Lock.from_buffer_copy(fcntl.fcntl(fd,fcntl.F_GETLK,bytes(Lock(fcntl.F_WRLCK,os.SEEK_SET,0,0,0))))
    finally:os.close(fd)

def peer_and_frame(server,process,expected):
    with server.accept()[0] as connection:
        connection.settimeout(10)
        peer=struct.unpack('3i',connection.getsockopt(socket.SOL_SOCKET,socket.SO_PEERCRED,12))
        assert peer==(process.pid,uid,uid),peer
        held=lock_owner();assert held.type==fcntl.F_WRLCK and held.pid==process.pid and held.start==0
        lines=Path('/proc/'+str(process.pid)+'/status').read_text().splitlines()
        status={line.split(':',1)[0]:line.split(':',1)[1].strip() for line in lines if line.split(':',1)[0] in ('Uid','CapEff','CapBnd','CapAmb','NoNewPrivs')}
        assert status['Uid']=='65534\t65534\t65534\t65534' and status['NoNewPrivs']=='1',status
        assert all(status[k]=='0000000000000000' for k in ('CapEff','CapBnd','CapAmb')),status
        statuses.append(status)
        size=struct.unpack('!I',exact(connection,4))[0];assert 0<size<=65536
        assert json.loads(exact(connection,size))==expected and connection.recv(1)==b''
        yield connection

def listener():
    server=socket.socket(socket.AF_UNIX,socket.SOCK_STREAM);server.bind(str(socket_path));server.listen(1);server.settimeout(10)
    os.chown(socket_path,0,uid);socket_path.chmod(0o660);return server

pem=(Path(__file__).with_name('resources')/'recovery-certificate.pem').read_text()
info=dict(schema=1,recoveryPort=9443,certificatePem=pem,certificateSha256=hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem)).hexdigest(),agentRequired=False)
status=dict(schema=1,keyReady=True,keySha256='b'*64,legacyKey=True,agentRequired=False)
try:
    for client,response in [('legacy',status),('recovery',info)]:
        expected=dict(schema=1,action='status' if client=='legacy' else 'recovery-info')
        for mode in ('ok','unknown'):
            with listener() as server:
                process=execute(client,mode)
                for connection in peer_and_frame(server,process,expected):
                    frame=json.dumps(response,separators=(',',':')).encode()
                    connection.sendall(struct.pack('!I',len(frame))+frame if mode=='ok' else b'\0\1\0\1')
                settle(process)
            socket_path.unlink();results.append(client+': '+('same-jvm-peer-and-fcntl-owner' if mode=='ok' else 'malformed-response-no-retry'))
        for label,change,undo in [
            ('public-socket',lambda:socket_path.chmod(0o666),lambda:socket_path.chmod(0o660)),
            ('writable-parent',lambda:base.chmod(0o775),lambda:base.chmod(0o755)),
            ('linked-socket',lambda:os.link(socket_path,base/'alias'),lambda:(base/'alias').unlink())]:
            with listener() as server:
                change();process=execute(client,'before');settle(process);undo();server.settimeout(.1)
                try:server.accept();raise AssertionError('Unsafe endpoint must not connect')
                except socket.timeout:pass
            socket_path.unlink();results.append(client+': '+label+'-no-connect')
        # This nonsecret fixture belongs to the listener, with explicit Root-group access for rename/cleanup.
        # The setup process has no DAC override; it must not traverse another UID's private directory.
        untrusted=base/'untrusted';untrusted.mkdir(mode=0o770);untrusted.chmod(0o770);os.chown(untrusted,uid,0)
        r,w=os.pipe();child=os.fork()
        if child==0:
            try:
                os.close(r);ordinary_user()
                with socket.socket(socket.AF_UNIX,socket.SOCK_STREAM) as server:
                    server.bind(str(untrusted/'control.sock'));server.listen(1);server.settimeout(10);os.write(w,b'R');os.close(w)
                    with server.accept()[0] as connection:connection.settimeout(10);assert connection.recv(1)==b''
                os._exit(0)
            except BaseException:os._exit(1)
        os.close(w);assert os.read(r,1)==b'R';os.close(r)
        (untrusted/'control.sock').rename(socket_path);os.chown(socket_path,0,uid);socket_path.chmod(0o660)
        process=execute(client,'before');settle(process);assert os.waitpid(child,0)[1]==0
        socket_path.unlink();untrusted.rmdir();results.append(client+': nonroot-peer-no-bytes')
    print(json.dumps(dict(tests=len(results),cases=results,actualJavaStatus=statuses[0],sameJvmPidEqualsKernelLockOwner=True,
                         runtimeMinimum=21,bytecodeRelease=11,nativeKeyOperations=0,actualInstalledMainAcceptance=False)))
finally:
    shutil.rmtree(base);shutil.rmtree(work)
