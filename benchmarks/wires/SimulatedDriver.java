// SPDX-License-Identifier: EPL-2.0
package bench;

import java.util.List;
import java.util.Map;
import org.eclipse.kura.channel.ChannelRecord;
import org.eclipse.kura.channel.ChannelFlag;
import org.eclipse.kura.channel.ChannelStatus;
import org.eclipse.kura.type.TypedValues;
import org.eclipse.kura.channel.listener.ChannelListener;
import org.eclipse.kura.configuration.ConfigurableComponent;
import org.eclipse.kura.core.configuration.metatype.Tad;
import org.eclipse.kura.core.configuration.metatype.Tscalar;
import org.eclipse.kura.driver.ChannelDescriptor;
import org.eclipse.kura.driver.Driver;
import org.eclipse.kura.driver.PreparedRead;

/** In-memory DS driver for isolated UI performance runs. No device I/O. */
public final class SimulatedDriver implements Driver, ConfigurableComponent {
    // Per simulated driver. Assets sharing both the address and point name
    // see the same register. Recreating this driver resets its test values.
    private final Map<String, Integer> registers = new java.util.concurrent.ConcurrentHashMap<>();
    public void connect() {}
    public void disconnect() {}
    public void read(List<ChannelRecord> records) {
        long time = System.currentTimeMillis();
        for (var record : records) {
            int wave = (int)(time / 1000 % 50);
            int generated = 1200 + wave + Math.floorMod(record.getChannelName().hashCode(), 500);
            record.setValue(TypedValues.newIntegerValue(registers.getOrDefault(key(record), generated)));
            record.setTimestamp(time);
            record.setChannelStatus(new ChannelStatus(ChannelFlag.SUCCESS));
        }
    }
    private static String key(ChannelRecord record) {
        return record.getChannelName() + ":" + record.getChannelConfig().get("register");
    }
    public void write(List<ChannelRecord> records) {
        for (var record : records) {
            if (record.getValue() != null && record.getValue().getValue() instanceof Integer value) {
                registers.put(key(record), value);
                record.setTimestamp(System.currentTimeMillis());
                record.setChannelStatus(new ChannelStatus(ChannelFlag.SUCCESS));
            } else {
                record.setChannelStatus(new ChannelStatus(ChannelFlag.FAILURE));
            }
        }
    }
    public void registerChannelListener(Map<String, Object> config, ChannelListener listener) {}
    public void unregisterChannelListener(ChannelListener listener) {}
    public PreparedRead prepareRead(List<ChannelRecord> records) {
        return new PreparedRead() {
            public void close() {}
            public List<ChannelRecord> getChannelRecords() { return records; }
            public List<ChannelRecord> execute() { read(records); return records; }
        };
    }
    public ChannelDescriptor getChannelDescriptor() {
        Tad address = new Tad();
        address.setId("register");
        address.setName("Register");
        address.setType(Tscalar.INTEGER);
        address.setDefault("0");
        address.setCardinality(0);
        address.setRequired(true);
        return () -> List.of(address);
    }
}
