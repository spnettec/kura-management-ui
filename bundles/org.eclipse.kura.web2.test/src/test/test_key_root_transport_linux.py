#!/usr/bin/env python3
# SPDX-License-Identifier: EPL-2.0
"""Linux-only framing/peer fixture, not native generation or installed-Core acceptance.

Run in a new disposable root container with /run and /tmp writable, JDK 21 and
the UI repository mounted read-only. No key service, keys, data or network needed.
"""
import argparse
import json
import os
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import sys
import tempfile

assert sys.platform == 'linux' and os.geteuid() == 0
assert Path('/.dockerenv').is_file(), 'Requires a disposable Docker namespace'
assert not Path('/etc/kura').exists() and not Path('/var/lib/kura-key-service').exists(), 'Never use an installed gateway'
parser = argparse.ArgumentParser()
parser.add_argument('--java', required=True, type=Path)
parser.add_argument('--probe-classes', type=Path)
options = parser.parse_args()
repository = Path(__file__).resolve().parents[3]
classes = repository / 'org.eclipse.kura.management.local/target/classes'
probe = Path(__file__).with_name('resources') / 'key-handoff-transport/TransportProbe.java'
socket_path = Path('/run/kura-key-service/control.sock')
assert not socket_path.parent.exists(), 'Requires an empty disposable namespace'
work = Path(tempfile.mkdtemp(prefix='kura-peer-'))
work.chmod(0o755)
if options.probe_classes is not None:
    shutil.copytree(options.probe_classes, work, dirs_exist_ok=True)
else:
    subprocess.run([str(options.java.with_name('javac')), '--release', '11', '-cp', str(classes), '-d', str(work), str(probe)], check=True, capture_output=True)
socket_path.parent.mkdir(mode=0o755)
uid = 65534
request = dict(schema=1, action='generation-handoff-read', handoffId='c92d40a1-5b13-4ec9-b85c-37cc5d0f44cc')
results = []

def execute(mode):
    def ordinary_user():
        os.setgroups([]); os.setgid(uid); os.setuid(uid)
    return subprocess.Popen([str(options.java), '-cp', str(work) + ':' + str(classes),
                             'org.eclipse.kura.management.local.internal.key.TransportProbe', mode],
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, preexec_fn=ordinary_user)

def settle(process):
    output, error = process.communicate(timeout=10)
    assert process.returncode == 0, error
    assert output.strip() == 'TRANSPORT_PROBE_OK ' + str(process.pid)

def exact(connection, size):
    data = b''
    while len(data) < size:
        part = connection.recv(size-len(data)); assert part
        data += part
    return data

def listener():
    peer = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    peer.bind(str(socket_path)); peer.listen(1); peer.settimeout(10)
    os.chown(socket_path, 0, uid); socket_path.chmod(0o660)
    return peer

try:
    for label, frame in [('same-jvm-pid-and-nonroot-core-uid', b'\0\0\0\2{}'),
                         ('malformed-reply-is-unknown', b'\0\1\0\1')]:
        with listener() as server:
            process = execute('ok' if label.startswith('same') else 'unknown')
            with server.accept()[0] as connection:
                connection.settimeout(10)
                pid, peer_uid, peer_gid = struct.unpack('3i', connection.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))
                assert (pid, peer_uid, peer_gid) == (process.pid, uid, uid)
                assert json.loads(exact(connection, struct.unpack('!I', exact(connection, 4))[0])) == request
                assert connection.recv(1) == b''
                connection.sendall(frame)
            settle(process); socket_path.unlink(); results.append(label)

    for label, change, undo in [
        ('world-writable-socket-before-dispatch', lambda: socket_path.chmod(0o666), lambda: socket_path.chmod(0o660)),
        ('writable-parent-before-dispatch', lambda: socket_path.parent.chmod(0o775), lambda: socket_path.parent.chmod(0o755)),
        ('linked-socket-before-dispatch', lambda: os.link(socket_path, socket_path.parent/'socket-alias'), lambda: (socket_path.parent/'socket-alias').unlink())]:
        with listener() as server:
            change(); process = execute('before'); settle(process); undo()
            server.settimeout(0.1)
            try:
                server.accept(); raise AssertionError('Preflight must not connect')
            except socket.timeout:
                pass
        socket_path.unlink(); results.append(label)

    # Root ownership/mode of the path must not substitute for actual peer identity.
    untrusted = socket_path.parent / 'untrusted'; untrusted.mkdir(mode=0o700); os.chown(untrusted, uid, uid)
    ready_r, ready_w = os.pipe(); child = os.fork()
    if child == 0:
        try:
            os.close(ready_r); os.setgroups([]); os.setgid(uid); os.setuid(uid)
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as server:
                server.bind(str(untrusted/'control.sock')); server.listen(1); server.settimeout(10)
                os.write(ready_w, b'R'); os.close(ready_w)
                with server.accept()[0] as connection:
                    connection.settimeout(10); assert connection.recv(1) == b''
            os._exit(0)
        except BaseException:
            os._exit(1)
    os.close(ready_w); assert os.read(ready_r, 1) == b'R'; os.close(ready_r)
    (untrusted/'control.sock').rename(socket_path); os.chown(socket_path, 0, uid); socket_path.chmod(0o660)
    process = execute('before'); settle(process)
    assert os.waitpid(child, 0)[1] == 0; socket_path.unlink(); results.append('nonroot-peer-no-request-bytes')
    print(json.dumps(dict(tests=len(results), cases=results, runtimeMinimum=21, bytecodeRelease=11,
                          nativeGenerationAcceptance=False, keyMaterialCreated=False)))
finally:
    shutil.rmtree(socket_path.parent); shutil.rmtree(work)
