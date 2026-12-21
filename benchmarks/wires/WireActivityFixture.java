// SPDX-License-Identifier: EPL-2.0
package bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.eclipse.kura.wire.WireEnvelope;
import org.eclipse.kura.wire.WireReceiver;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

/** Test-only. Drive the first simulated asset of each four-node chain through Kura's own input. */
public final class WireActivityFixture implements BundleActivator {
    private static final Path MODE = Path.of("/opt/eclipse/kura/siblings/yofc-demo/activity.mode");
    private final ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor();
    private List<ServiceReference<WireReceiver>> sources = List.of();
    private long tick;
    private String last = "off";
    private long sent;
    private long failures;

    @Override public void start(BundleContext context) {
        clock.scheduleWithFixedDelay(() -> {
            try {
                String mode = Files.exists(MODE) ? Files.readString(MODE).trim() : "off";
                if (!last.equals(mode)) {
                    System.out.println("WireActivityFixture mode=" + last + " triggers=" + sent + " failures=" + failures);
                    sent = failures = tick = 0;
                    last = mode;
                    sources = List.of();
                }
                if (!List.of("demo", "sweep", "burst", "single").contains(mode)) { return; }
                if (tick++ % 50 == 0) { sources = discover(context); }
                if (sources.isEmpty()) { return; }
                int n = switch (mode) {
                case "sweep" -> 25;
                case "burst" -> 50;
                case "single" -> tick == 1 ? 1 : 0;
                default -> tick % 3 == 1 ? 4 : 0;
                };
                for (int i = 0; i < n; i++) {
                    int position = switch (mode) {
                    case "sweep" -> (int) (((tick - 1) * 25 + i) % sources.size());
                    case "burst" -> (int) (((tick - 1) * 5 + i / 10) % sources.size());
                    case "single" -> 0;
                    default -> (int) ((tick / 3 + 59L * i) % sources.size());
                    };
                    var ref = sources.get(position);
                    var receiver = context.getService(ref);
                    if (receiver == null) { failures++; continue; }
                    try {
                        receiver.onWireReceive(new WireEnvelope("bench.Sim", List.of()));
                        sent++;
                    } finally { context.ungetService(ref); }
                }
            } catch (Exception ex) {
                if (++failures == 1) { System.out.println("WireActivityFixture " + ex.getClass().getName()); }
            }
        }, 1000, 100, TimeUnit.MILLISECONDS);
    }

    private List<ServiceReference<WireReceiver>> discover(BundleContext ctx) throws Exception {
        var drivers = ctx.getAllServiceReferences("org.eclipse.kura.driver.Driver", null);
        if (drivers == null || drivers.length != 250) { return List.of(); }
        Map<String,Boolean> simulated = new HashMap<>();
        for (var ref : drivers) {
            if (!"bench.Sim".equals(ref.getProperty("service.factoryPid"))) { return List.of(); }
            simulated.put((String)ref.getProperty("kura.service.pid"), true);
        }
        var receivers = ctx.getServiceReferences(WireReceiver.class, "(service.factoryPid=org.eclipse.kura.wire.WireAsset)");
        if (receivers.size() != 1000) { return List.of(); }
        var result = new ArrayList<ServiceReference<WireReceiver>>();
        for (var ref : receivers) {
            String pid = String.valueOf(ref.getProperty("kura.service.pid"));
            String driver = String.valueOf(ref.getProperty("driver.pid"));
            if (!simulated.containsKey(driver) || !pid.matches("Asset-[0-9]{3}-0[1-4]")
                    || !driver.equals("PLC-" + pid.substring(6,9))) { return List.of(); }
            if (pid.endsWith("-01")) { result.add(ref); }
        }
        result.sort(Comparator.comparing(r -> String.valueOf(r.getProperty("kura.service.pid"))));
        return result.size() == 250 ? result : List.of();
    }

    @Override public void stop(BundleContext context) {
        clock.shutdownNow();
    }
}
