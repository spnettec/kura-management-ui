// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.LocalRequest.*;

import java.io.StringReader;
import java.math.BigInteger;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import org.eclipse.kura.asset.AssetService;
import org.eclipse.kura.channel.*;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.identity.IdentityService;
import org.eclipse.kura.management.local.internal.LocalObject;
import org.eclipse.kura.management.local.internal.BundleLabels;
import org.eclipse.kura.type.*;

/** Read descriptors on demand. A point write is a single dispatch, never a configuration save or a retry. */
@Path("/local/v1/points")
@Produces(MediaType.APPLICATION_JSON)
public final class PointResource {
    IdentityService identities;
    ComponentLifecycle components;
    volatile AssetService assets;
    private final Semaphore writing = new Semaphore(1);

    record Choice(String value, String label) {}
    record Column(String id, String name, String type, String description, boolean required, String initial,
            String min, String max, List<Choice> options) {
        static Column from(AD ad, BundleLabels labels) {
            var options = ad.getOption() == null ? List.<Choice>of() :
                    ad.getOption().stream().map(o -> new Choice(o.getValue(), labels == null ? o.getLabel() : labels.option(ad, o))).toList();
            return new Column(ad.getId(), labels == null ? ad.getName() : labels.name(ad), ad.getType().name(),
                    labels == null ? ad.getDescription() : labels.description(ad),
                    ad.isRequired(),ad.getDefault(),ad.getMin(),ad.getMax(),options);
        }
    }

    @GET @RolesAllowed("kura.admin") @Path("descriptor")
    public Response descriptor(@Context HttpServletRequest request, @Context SecurityContext security,
            @QueryParam("driver") String driver, @QueryParam("factory") String factory,
            @QueryParam("locale") String locale) {
        try {
            permitted(request,security,identities,"kura.admin");
            if ((driver == null) == (factory == null) || locale != null && !BundleLabels.supported(locale)) return error(400,"INVALID_ARGUMENT");
            var catalog = new FactoryCatalog(components);
            LegacyChannels schema;
            if (driver != null && catalog.drivers.containsKey(driver)) {
                schema = LegacyChannels.forDriver(components.context,driver);
            } else if (factory != null && catalog.types.containsKey(factory) && catalog.types.get(factory).driver()) {
                schema = LegacyChannels.forFactory(components.driverTypes,factory);
            } else return error(404,"NOT_FOUND");
            var labels = locale == null ? null : BundleLabels.descriptor(locale, () ->
                    driver != null ? BundleLabels.driver(components.configuration, driver) : schema.driverDefinition());
            return json(200, Map.of("columns",schema.descriptors().stream().map(ad -> Column.from(ad, labels)).toList()));
        } catch (SecurityException denied) { return error(403,"FORBIDDEN"); }
        catch (Exception | LinkageError invalid) { return error(422,"SCHEMA_UNAVAILABLE"); }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException();
    }
    private static String string(JsonObject obj, String key) {
        var x = obj.get(key);
        require(x != null && x.isJsonPrimitive() && x.getAsJsonPrimitive().isString());
        String value = x.getAsString();
        require(value.length() <= 16384);
        if (!"value".equals(key)) {
            require(!value.isBlank() && value.length() <= 256 && value.codePoints().noneMatch(Character::isISOControl));
        }
        return value;
    }

    // Values cross the browser as strings so an INT64 or BIGINTEGER is never rounded by JavaScript.
    private static final Pattern INTEGER = Pattern.compile("-?[0-9]+");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");

    private static Object scalar(DataType type, String value) {
        if (type != DataType.STRING && type != DataType.BYTE_ARRAY) require(value.length() <= 1024);
        return switch (type) {
            case STRING -> value;
            case BYTE_ARRAY -> Base64.getDecoder().decode(value);
            case BOOLEAN -> {
                require("true".equals(value) || "false".equals(value));
                yield Boolean.valueOf(value);
            }
            case INTEGER -> { require(INTEGER.matcher(value).matches()); yield Integer.valueOf(value); }
            case LONG -> { require(INTEGER.matcher(value).matches()); yield Long.valueOf(value); }
            case BIGINTEGER -> { require(INTEGER.matcher(value).matches()); yield new BigInteger(value); }
            case FLOAT -> {
                require(DECIMAL.matcher(value).matches());
                float number = Float.parseFloat(value);
                require(Float.isFinite(number));
                yield number;
            }
            case DOUBLE -> {
                require(DECIMAL.matcher(value).matches());
                double number = Double.parseDouble(value);
                require(Double.isFinite(number));
                yield number;
            }
            default -> throw new IllegalArgumentException();
        };
    }

    static TypedValue<?> value(DataType type, String text) throws Exception {
        if (!type.name().endsWith("S")) return TypedValues.newTypedValue(scalar(type,text));
        var element = DataType.valueOf(type.name().substring(0,type.name().length()-1));
        var result = new ArrayList<Object>();
        try (var reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            require(reader.peek() == JsonToken.BEGIN_ARRAY);
            reader.beginArray();
            while (reader.hasNext()) {
                require(result.size() < 1024);
                if (element == DataType.BOOLEAN) {
                    require(reader.peek() == JsonToken.BOOLEAN);
                    result.add(reader.nextBoolean());
                } else {
                    require(reader.peek() == (element == DataType.STRING ? JsonToken.STRING : JsonToken.NUMBER));
                    result.add(scalar(element,reader.nextString()));
                }
            }
            reader.endArray();
            require(reader.peek() == JsonToken.END_DOCUMENT);
        }
        return switch (type) {
            case BOOLEANS -> TypedValues.newBooleanValues(result.toArray(Boolean[]::new));
            case INTEGERS -> TypedValues.newIntegerValues(result.toArray(Integer[]::new));
            case LONGS -> TypedValues.newLongValues(result.toArray(Long[]::new));
            case BIGINTEGERS -> TypedValues.newBigIntegerValues(result.toArray(BigInteger[]::new));
            case DOUBLES -> TypedValues.newDoubleValues(result.toArray(Double[]::new));
            case FLOATS -> TypedValues.newFloatValues(result.toArray(Float[]::new));
            case STRINGS -> TypedValues.newStringValues(result.toArray(String[]::new));
            default -> throw new IllegalArgumentException();
        };
    }

    static List<ChannelRecord> records(JsonObject entries, Map<String,Channel> channels) throws Exception {
        require(!entries.isEmpty() && entries.size() <= 16);
        var result = new ArrayList<ChannelRecord>();
        var names = new HashSet<String>();
        for (int i=0; i<entries.size(); i++) {
            var item = entries.getAsJsonObject(Integer.toString(i));
            require(item != null && item.keySet().equals(Set.of("channel","type","value")));
            var name = string(item,"channel");
            var channel = channels.get(name);
            require(names.add(name) && channel != null && channel.isEnabled() && name.equals(channel.getName())
                    && (channel.getType() == ChannelType.WRITE || channel.getType() == ChannelType.READ_WRITE)
                    && channel.getValueType().name().equals(string(item,"type")));
            result.add(ChannelRecord.createWriteRecord(name,value(channel.getValueType(),string(item,"value"))));
        }
        return result;
    }

    record Result(String name, String status) {
        static Result from(ChannelRecord r) {
            var status = r.getChannelStatus();
            return new Result(r.getChannelName(),status == null || status.getChannelFlag() == null
                    ? "UNKNOWN" : status.getChannelFlag().name());
        }
    }

    @POST @RolesAllowed("kura.admin") @Path("write") @Consumes(MediaType.APPLICATION_JSON)
    public Response write(@Context HttpServletRequest request, @Context SecurityContext security, String raw) {
        String user;
        try { user = permitted(request,security,identities,"kura.admin"); }
        catch (SecurityException denied) { return error(403,"FORBIDDEN"); }
        return dispatch(user, raw);
    }

    public Response remoteWrite(String raw) {
        return dispatch("management-bridge", raw);
    }

    public Response remoteRead(JsonObject query) {
        try {
            var service = assets;
            if (service == null) return error(503,"SERVICE_UNAVAILABLE");
            String pid = string(query, "pid");
            var asset = service.getAsset(pid);
            if (asset == null) return error(404,"NOT_FOUND");
            var channels = asset.getAssetConfiguration().getAssetChannels();
            var names = new LinkedHashSet<String>();
            for (var entry : query.getAsJsonArray("channels")) {
                String name = entry.getAsString();
                var channel = channels.get(name);
                require(names.add(name) && names.size() <= 20 && channel != null && channel.isEnabled()
                        && name.equals(channel.getName()) && (channel.getType() == ChannelType.READ
                        || channel.getType() == ChannelType.READ_WRITE));
            }
            require(!names.isEmpty() && service.getAsset(pid) == asset);
            var readings = new ArrayList<Map<String,Object>>();
            for (var record : asset.read(new LinkedHashSet<>(names))) {
                require(names.remove(record.getChannelName()));
                var item = new LinkedHashMap<String,Object>();
                item.put("name",record.getChannelName());
                item.put("timestamp",record.getTimestamp());
                if (record.getUnit() != null) item.put("unit",record.getUnit());
                if (record.getValueType() != null) item.put("valueType",record.getValueType().name());
                item.put("channelStatus",Map.of("channelFlag",Result.from(record).status()));
                if (record.getValue() != null) {
                    Object value = record.getValue().getValue();
                    if (value instanceof byte[] bytes) value = Base64.getEncoder().encodeToString(bytes);
                    if (value instanceof Long || value instanceof BigInteger) value = value.toString();
                    if (value instanceof Long[] || value instanceof BigInteger[])
                        value = Arrays.stream((Object[])value).map(String::valueOf).toList();
                    item.put("value",value);
                }
                readings.add(item);
            }
            require(names.isEmpty());
            return json(200,Map.of("readings",readings));
        } catch (Exception | LinkageError e) {
            return error(503,"READ_FAILED");
        }
    }

    private Response dispatch(String user, String raw) {
        if (!writing.tryAcquire()) return error(429,"BUSY");
        boolean sent = false;
        try {
            var command = LocalObject.strict(raw,65536);
            require(command.keySet().equals(Set.of("pid","revision","driver","entries")));
            String pid = string(command,"pid");
            String revision = string(command,"revision");
            var service = assets;
            if (service == null) return error(503,"SERVICE_UNAVAILABLE");
            var asset = service.getAsset(pid);
            if (asset == null) return error(404,"NOT_FOUND");
            var config = asset.getAssetConfiguration();
            if (!string(command,"driver").equals(config.getDriverPid())) return error(409,"CONFLICT");
            var records = records(command.getAsJsonObject("entries"),config.getAssetChannels());
            if (!revision.equals(components.revisions.readRevisionView(pid).revision())
                    || service.getAsset(pid) != asset) return error(409,"CONFLICT");
            audit(user,"POINT_WRITE","DISPATCH");
            sent = true;
            asset.write(records);
            var results = records.stream().map(Result::from).toList();
            audit(user,"POINT_WRITE",results.stream().allMatch(r -> "SUCCESS".equals(r.status)) ? "SUCCESS" : "CHECK");
            return json(200,Map.of("pid",pid,"results",results));
        } catch (Exception | LinkageError e) {
            audit(user,"POINT_WRITE",sent ? "RESULT_UNKNOWN" : "REJECTED");
            return sent ? error(503,"RESULT_UNKNOWN") : error(400,"INVALID_ARGUMENT");
        } finally { writing.release(); }
    }
}
