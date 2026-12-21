/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.key;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Only the disposable Linux framing fixture; it sends status or public recovery metadata, never a key write. */
public final class MainPeerProbe {
    public static void main(String[] args) throws Exception {
        String client=args[0],mode=args[1]; boolean returned=false;
        try (FileChannel file=FileChannel.open(Path.of("/run/kura-key-service/workflow-probe.lock"),StandardOpenOption.READ,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
                FileLock lock=file.tryLock()) {
            if (lock==null) { throw new AssertionError(); }
            try {
                if (client.equals("legacy")) {
                    var result=new GatewayKeyClient().call(GatewayKeyProtocol.request("status"));
                    if (!mode.equals("ok") || !"STATUS".equals(result.state) || !"ROOT_READ".equals(result.resultSource)) { throw new AssertionError(); }
                } else {
                    String result=new GatewayRecoveryClient().call();
                    if (!mode.equals("ok") || !result.contains("certificateSha256") || result.contains("PRIVATE KEY")) { throw new AssertionError(); }
                }
                returned=true;
            } catch (GatewayKeyClient.BeforeDispatch failure) {
                if (!client.equals("legacy") || !mode.equals("before") || !failure.getReason().equals("UNAVAILABLE")) { throw new AssertionError(); }
            } catch (IOException failure) {
                if (mode.equals("ok") || (client.equals("legacy") && mode.equals("before"))
                        || !failure.getMessage().equals(client.equals("legacy")?"UNKNOWN":"UNAVAILABLE")) { throw new AssertionError(); }
            }
            if (returned!=mode.equals("ok")) { throw new AssertionError(); }
        }
        System.out.println("MAIN_PEER_PROBE_OK "+ProcessHandle.current().pid());
    }
}
