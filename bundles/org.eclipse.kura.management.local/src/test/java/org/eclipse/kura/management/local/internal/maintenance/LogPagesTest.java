/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.maintenance;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.eclipse.kura.log.LogEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogPagesTest {
    @TempDir Path root;
    private Path file;

    @BeforeEach void setup() throws Exception { file = root.toRealPath().resolve("kura.log"); }

    private LogPages.Page page(String before, String after, int limit) throws Exception {
        var attributes = Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes.class);
        try (var input = Files.newByteChannel(file)) {
            return LogPages.scan(input,attributes.fileKey() + ":" + attributes.creationTime(),
                    new LogPages.Request(before,after,limit));
        }
    }

    @Test void captureBeforeApplyReturnsOnlyNewFileEntries() throws Exception {
        Files.writeString(file,"old\n");
        var attributes = Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes.class);
        LogPages.Page mark;
        try (var input = Files.newByteChannel(file)) {
            mark = LogPages.scan(input,attributes.fileKey() + ":" + attributes.creationTime(),LogPages.Request.position());
        }
        assertTrue(mark.rows().isEmpty());
        assertNull(mark.before());
        assertTrue(page(null,mark.after(),10).rows().isEmpty());
        Files.writeString(file,"first\nsecond\n",StandardOpenOption.APPEND);
        assertEquals(List.of("second","first"),page(null,mark.after(),10).rows().stream().map(LogPages.Row::text).toList());
    }

    @Test void reversePagingIsInclusiveOfEmptyLinesAndStableAcrossAppends() throws Exception {
        var lines = IntStream.range(0,5207).mapToObj(i -> i%13 == 0 ? "" : "行" + i + " · " + "文本".repeat(40)).toList();
        Files.writeString(file,String.join("\r\n",lines) + "\r\n");
        var first = page(null,null,200);
        assertEquals(200,first.rows().size());
        Files.writeString(file,"new 1\nnew 2\nnew 3\n",StandardOpenOption.APPEND);
        var history = new ArrayList<>(first.rows());
        var next = first;
        while (next.before() != null) {
            next = page(next.before(),null,200);
            assertFalse(next.rows().isEmpty());
            assertTrue(history.size() <= lines.size());
            history.addAll(next.rows());
        }
        assertEquals(lines.size(),history.size());
        assertEquals(lines.size(),history.stream().map(LogPages.Row::id).distinct().count());
        for (int i=0; i<lines.size(); i++) assertEquals(lines.get(i),history.get(history.size()-1-i).text());
        var more = page(null,first.after(),2);
        assertEquals(List.of("new 2","new 1"),more.rows().stream().map(LogPages.Row::text).toList());
        assertTrue(more.catchingUp());
        var last = page(null,more.after(),2);
        assertEquals(List.of("new 3"),last.rows().stream().map(LogPages.Row::text).toList());
        assertFalse(last.catchingUp());
        assertEquals(last.after(),page(null,last.after(),2).after());
    }

    @Test void waitForACompleteLineAcrossAMultibyteWrite() throws Exception {
        Files.createFile(file);
        var empty = page(null,null,25);
        assertTrue(empty.rows().isEmpty());
        assertNull(empty.before());
        byte[] utf8 = "网关 ✓\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(file,new byte[]{utf8[0]},StandardOpenOption.APPEND);
        assertEquals(empty.after(),page(null,null,25).after());
        var half = page(null,empty.after(),25);
        assertTrue(half.rows().isEmpty());
        Files.write(file,java.util.Arrays.copyOfRange(utf8,1,utf8.length),StandardOpenOption.APPEND);
        assertEquals("网关 ✓",page(null,half.after(),25).rows().getFirst().text());
    }

    @Test void rotationAndSameInodeTruncationDoNotSpliceDifferentFiles() throws Exception {
        Files.writeString(file,"A\nB\nC\n");
        var previous = page(null,null,2);
        Files.writeString(file,"D\nE\nF\nG\n");
        assertThrows(LogPages.Changed.class,() -> page(null,previous.after(),2));
        assertThrows(LogPages.Changed.class,() -> page(previous.before(),null,2));
        var stable = page(null,null,1);
        Files.move(file,file.resolveSibling("rolled"));
        Files.writeString(file,"D\nE\nF\nG\n");
        assertThrows(LogPages.Changed.class,() -> page(null,stable.after(),2));
        Files.writeString(file,"A\n");
        assertThrows(LogPages.Changed.class,() -> page(stable.before(),null,2));
    }

    @Test void largeLinesCannotPreventProgress() throws Exception {
        Files.writeString(file,"start\n" + "界".repeat(2*LogPages.WINDOW/3) + "\nend\n");
        var result = page(null,null,10);
        assertEquals("end",result.rows().getFirst().text());
        var huge = page(result.before(),null,10);
        assertTrue(huge.rows().getFirst().truncated());
        assertTrue(huge.rows().getFirst().text().length() <= LogPages.MAX_LINE);
        for (int i=0; i<4 && huge.before()!=null; i++) huge = page(huge.before(),null,10);
        assertNull(huge.before());
        assertEquals("start",huge.rows().getLast().text());
    }

    @Test void malformedAndConflictingCursorsAreRejected() throws Exception {
        Files.createFile(file);
        assertThrows(IllegalArgumentException.class,() -> page("abc",null,0));
        assertThrows(IllegalArgumentException.class,() -> page("abc",null,251));
        assertThrows(IllegalArgumentException.class,() -> page("abc","def",25));
        for (String raw : List.of("a","../path","0".repeat(32)+":-1","a".repeat(32)+":"+"9".repeat(19))) {
            assertThrows(IllegalArgumentException.class,() -> page(null,raw,1));
        }
    }

    @Test void liveBufferExpiresOldCursorsKeepsFieldsAndSupportsBidirectionalReads() {
        var events = new LogPages.Events();
        var empty = events.page(new LogPages.Request(null,null,4));
        for (int i=0; i<1010; i++) events.newLogEntry(new LogEntry(Map.of(
                "MESSAGE","测试 "+i,"PRIORITY","WARN","_PID",23,"STACKTRACE","at X()"),i+100));
        assertThrows(LogPages.Changed.class,() -> events.page(new LogPages.Request(null,empty.after(),1)));
        var latest = events.page(new LogPages.Request(null,null,4));
        var mark = events.page(LogPages.Request.position());
        assertTrue(mark.rows().isEmpty());
        assertEquals(latest.after(),mark.after());
        var first = latest.rows().getFirst();
        assertEquals("测试 1009",first.text());
        assertEquals(1109L,first.timestamp());
        assertTrue(first.details().contains("_PID=23"));
        assertEquals("at X()",first.stack());
        assertEquals("WARN",first.priority());
        assertEquals("1005",events.page(new LogPages.Request(latest.before(),null,4)).rows().getFirst().id());
        events.newLogEntry(new LogEntry(Map.of("MESSAGE","follow")));
        assertEquals("follow",events.page(new LogPages.Request(null,latest.after(),4)).rows().getFirst().text());
        assertThrows(LogPages.Changed.class,() -> new LogPages.Events().page(new LogPages.Request(null,latest.after(),4)));
    }
}
