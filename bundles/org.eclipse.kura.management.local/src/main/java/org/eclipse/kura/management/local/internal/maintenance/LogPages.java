/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.maintenance;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

import org.eclipse.kura.log.LogEntry;
import org.eclipse.kura.log.listener.LogListener;

/** Newest first. File cursors are byte boundaries, provider cursors are event sequences. */
final class LogPages {
    static final int WINDOW = 512 * 1024;
    static final int MAX_LINE = 32 * 1024;
    static final int MAX_EVENTS = 1000;
    static final int MAX_COUNT = 250;

    private LogPages() {}

    record Row(String id, String text, Long timestamp, String priority, String details, String stack, boolean truncated) {
        int weight() { return text.length() + details.length() + stack.length() + priority.length() + 64; }
    }
    record Page(List<Row> rows, String before, String after, boolean catchingUp) {}
    record Request(String before, String after, int limit, boolean positionOnly) {
        Request(String before, String after, int limit) { this(before,after,limit,false); }
        static Request position() { return new Request(null,null,1,true); }
        Request {
            if (positionOnly && (before != null || after != null)) throw new IllegalArgumentException();
            if (before != null && after != null || limit < 1 || limit > MAX_COUNT) throw new IllegalArgumentException();
        }
        boolean forward() { return after != null; }
        String cursor() { return forward() ? after : before; }
        long offset() {
            String value = cursor();
            if (value == null || !value.matches("[a-f0-9]{32}:[0-9]{1,19}")) throw new IllegalArgumentException();
            return Long.parseLong(value.substring(33));
        }
    }
    static final class Changed extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static byte[] read(SeekableByteChannel channel, long from, long to) throws IOException {
        if (from < 0 || to < from || to - from > WINDOW) throw new IllegalArgumentException();
        ByteBuffer data = ByteBuffer.allocate((int) (to - from));
        channel.position(from);
        while (data.hasRemaining()) if (channel.read(data) <= 0) throw new Changed();
        return data.array();
    }

    // The preceding bytes also detect copy-truncate rotation when the inode survives.
    private static String cursor(SeekableByteChannel channel, String generation, long offset) throws IOException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(generation.getBytes(StandardCharsets.UTF_8));
            digest.update(read(channel, Math.max(0, offset - 64), offset));
            return HexFormat.of().formatHex(digest.digest(), 0, 16) + ":" + offset;
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static Page file(Path path, Request request) throws IOException {
        try (var directory = LogFiles.directory(path.getParent())) {
            var name = path.getFileName();
            BasicFileAttributes attrs = LogFiles.attributes(directory,name);
            try (var input = LogFiles.open(directory,name)) {
                var current = LogFiles.attributes(directory,name);
                if (!Objects.equals(current.fileKey(),attrs.fileKey())) throw new Changed();
                String generation = path + ":" + attrs.fileKey() + ":" + attrs.creationTime();
                return scan(input,generation,request);
            }
        }
    }

    static Page scan(SeekableByteChannel input, String generation, Request request) throws IOException {
        long size = input.size();
        if (request.positionOnly()) return new Page(List.of(),null,cursor(input,generation,size),false);
        long at = request.cursor() == null ? size : request.offset();
        if (at > size || request.cursor() != null && !cursor(input,generation,at).equals(request.cursor())) {
            throw new Changed();
        }
        long base = request.forward() ? at : Math.max(0,at - WINDOW);
        long end = request.forward() ? at + Math.min(WINDOW,size-at) : at;
        byte[] data = read(input,base,end);
        int start = 0;
        int stop = data.length;
        var rows = new ArrayList<Row>();
        boolean catchingUp = false;
        if (request.forward()) {
            stop = 0;
            for (int i = 0; i < data.length && rows.size() < request.limit(); i++) {
                if (data[i] != '\n') continue;
                rows.add(line(data,base,stop,i,false));
                stop = i + 1;
            }
            // Wait for complete UTF-8 lines, unless a single line exceeds the whole window.
            if (stop == 0 && data.length == WINDOW) {
                rows.add(line(data,base,0,data.length,true));
                stop = data.length;
            }
            catchingUp = stop < data.length && rows.size() == request.limit() || end < size;
            Collections.reverse(rows);
        } else {
            if (request.before() == null) {
                while (stop > 0 && data[stop - 1] != '\n') stop--;
                if (stop == 0 && data.length == WINDOW) stop = data.length;
            }
            start = stop;
            while (start > 0 && rows.size() < request.limit()) {
                boolean complete = data[start-1] == '\n';
                int last = complete ? start - 1 : start;
                int first = last;
                while (first > 0 && data[first - 1] != '\n') first--;
                if (first == 0 && base > 0 && !rows.isEmpty()) break;
                rows.add(line(data,base,first,last,!complete || first == 0 && base > 0));
                start = first;
            }
        }
        long left = base + start;
        return new Page(rows,left == 0 ? null : cursor(input,generation,left),
                cursor(input,generation,base + stop),catchingUp);
    }

    private static Row line(byte[] bytes, long base, int start, int end, boolean split) {
        if (end > start && bytes[end - 1] == '\r') end--;
        boolean clipped = end - start > MAX_LINE;
        if (clipped) {
            end = start + MAX_LINE;
            while (end > start && (bytes[end] & 0xc0) == 0x80) end--;
        }
        String text = new String(bytes,start,end-start,StandardCharsets.UTF_8);
        return new Row(Long.toString(base + start),text,null,"","","",split || clipped);
    }

    static final class Events implements LogListener {
        private final ArrayDeque<Row> ring = new ArrayDeque<>();
        private final String generation = UUID.randomUUID().toString().replace("-","") + ":";
        private int weight;
        private long next;

        private static String trim(String text, int max) {
            return text.length() > max ? text.substring(0,max) : text;
        }

        @Override
        public void newLogEntry(LogEntry entry) {
            // A broken provider must not stop Kura's log reader thread.
            try { accept(entry); } catch (RuntimeException ignored) { /* Malformed event. */ }
        }

        private void accept(LogEntry entry) {
            var properties = entry.getProperties();
            String message = Objects.toString(properties.get("MESSAGE"),"");
            String stack = Objects.toString(properties.get("STACKTRACE"),"");
            String priority = trim(Objects.toString(properties.get("PRIORITY"),""),32);
            StringBuilder detail = new StringBuilder();
            for (var item : new TreeMap<>(properties).entrySet()) {
                String key = item.getKey();
                if ("MESSAGE".equals(key) || "STACKTRACE".equals(key)) continue;
                if (detail.length() >= 4096) break;
                if (!detail.isEmpty()) detail.append('\n');
                detail.append(trim(key,128)).append('=').append(trim(Objects.toString(item.getValue(),""),4096));
            }
            synchronized (this) {
                var row = new Row(Long.toString(next++),trim(message,MAX_LINE),entry.getTimestamp(),priority,
                        trim(detail.toString(),4096),trim(stack,MAX_LINE),message.length() > MAX_LINE
                                || stack.length() > MAX_LINE || detail.length() > 4096);
                ring.addLast(row);
                weight += row.weight();
                while (ring.size() > MAX_EVENTS || weight > 2 * WINDOW) weight -= ring.removeFirst().weight();
            }
        }

        synchronized Page page(Request request) {
            if (request.positionOnly()) return new Page(List.of(),null,generation + next,false);
            long first = next - ring.size();
            long at = request.cursor() == null ? next : request.offset();
            if (at < first || at > next || request.cursor() != null && !(generation + at).equals(request.cursor())) {
                throw new Changed();
            }
            var rows = new ArrayList<Row>();
            var it = request.forward() ? ring.iterator() : ring.descendingIterator();
            int size = 0;
            while (it.hasNext() && rows.size() < request.limit()) {
                var row = it.next();
                if ((Long.parseLong(row.id()) >= at) != request.forward()) continue;
                if (size + row.weight() > WINDOW) break;
                rows.add(row);
                size += row.weight();
            }
            if (request.forward()) Collections.reverse(rows);
            long low = request.forward() ? at : at - rows.size();
            long high = request.forward() ? at + rows.size() : at;
            return new Page(rows,low > first ? generation + low : null,generation + high,request.forward() && high < next);
        }
    }
}
