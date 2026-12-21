/* Copyright (c) 2026 YOFC. SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.remote;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.eclipse.kura.management.RemoteManagementService.Failure;
import org.eclipse.kura.management.RemoteManagementService.Reason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.CleanupMode;

class RemoteRenewalJournalTest {
    @TempDir(cleanup=CleanupMode.NEVER) Path temporary;
    private static String id() { return UUID.randomUUID().toString(); }
    private RemoteRenewalJournal journal() { return new RemoteRenewalJournal(temporary.resolve("journal")); }
    private static Map<String,String> unknown(String operation) { return Map.of("operationId",operation,"state","UNKNOWN"); }
    private static Map<String,String> hashes(Path root) throws Exception {
        try(var paths=Files.walk(root)) {
            Map<String,String> result=new TreeMap<>();
            for(Path file:paths.filter(Files::isRegularFile).collect(Collectors.toList())) { result.put(root.relativize(file).toString(),CertificateMaterial.hash(Files.readAllBytes(file))); }return result;
        }
    }
    @Test void knownPreflightRejectionSurvivesRestartWithoutCallingAnAgentOrStoringRawInput() throws Exception {
        String operation=id();AtomicInteger writes=new AtomicInteger();RemoteRenewalJournal journal=journal();
        Map<String,String> result=journal.submit(operation,RenewalProtocolTest.hash('a'),"admin",()->{throw new IllegalArgumentException("PRIVATE KEY MUST NOT BE PERSISTED");},value->{throw new AssertionError();});
        assertEquals("REJECTED",result.get("state"));assertEquals("SERVER_PREFLIGHT",result.get("resultSource"));
        assertEquals(result,journal().original(operation,value->{writes.incrementAndGet();throw new AssertionError();}));assertEquals(0,writes.get());
        try(var files=Files.walk(temporary)) { for(Path file:files.filter(Files::isRegularFile).collect(Collectors.toList())) { assertFalse(Files.readString(file).contains("PRIVATE KEY")); } }
    }
    @Test void successfulOriginalReceiptNeverDependsOnLaterCurrentStateAndDuplicateSubmissionNeverWrites() throws Exception {
        String operation=id();Map<String,String> fields=RenewalProtocolTest.fields();AtomicInteger calls=new AtomicInteger();
        RemoteRenewalJournal journal=journal();Map<String,String> result=journal.submit(operation,RenewalProtocolTest.hash('a'),"session-admin",
                ()->new RemoteRenewalJournal.Prepared(fields,()->{calls.incrementAndGet();return RenewalProtocolTest.applied(operation,fields);}),value->{throw new AssertionError();});
        Map<String,String> before=hashes(temporary);
        assertEquals(result,journal().original(operation,value->{throw new AssertionError("must not query a current or replacement identity");}));assertEquals(before,hashes(temporary));
        assertThrows(Exception.class,()->journal.submit(operation,RenewalProtocolTest.hash('b'),"session-admin",()->{calls.incrementAndGet();throw new AssertionError();},RemoteRenewalJournalTest::unknown));
        assertEquals(1,calls.get());
    }
    @Test void uncertainWriteUsesOnlyOriginalIdReadsAndDoesNotBackfillOrRedispatch() throws Exception {
        String operation=id();Map<String,String> fields=RenewalProtocolTest.fields();AtomicInteger writes=new AtomicInteger(),reads=new AtomicInteger();RemoteRenewalJournal journal=journal();
        Map<String,String> result=journal.submit(operation,RenewalProtocolTest.hash('a'),"session-admin",()->new RemoteRenewalJournal.Prepared(fields,()->{writes.incrementAndGet();throw new Failure(Reason.UNKNOWN);}),RemoteRenewalJournalTest::unknown);
        assertEquals("UNKNOWN",result.get("state"));Map<String,String> before=hashes(temporary);
        Map<String,String> resolved=journal().original(operation,value->{assertEquals(operation,value);reads.incrementAndGet();return RenewalProtocolTest.applied(value,fields);});
        assertEquals("APPLIED",resolved.get("state"));assertEquals(before,hashes(temporary));assertEquals(1,writes.get());assertEquals(1,reads.get());
        assertFalse(Files.exists(temporary.resolve("journal").resolve(operation).resolve("result.json")));
    }
    @Test void unresolvedOriginalFencesAnotherUuidBeforeItsPreflight() throws Exception {
        String operation=id(),next=id();Map<String,String> fields=RenewalProtocolTest.fields();AtomicInteger preflight=new AtomicInteger();RemoteRenewalJournal journal=journal();
        journal.submit(operation,RenewalProtocolTest.hash('a'),"session-admin",()->new RemoteRenewalJournal.Prepared(fields,()->{throw new Failure(Reason.UNKNOWN);}),RemoteRenewalJournalTest::unknown);
        Map<String,String> rejected=journal.submit(next,RenewalProtocolTest.hash('b'),"admin",()->{preflight.incrementAndGet();throw new AssertionError();},RemoteRenewalJournalTest::unknown);
        assertEquals("REJECTED",rejected.get("state"));assertEquals("RECOVERY_REQUIRED",rejected.get("rejectionCode"));assertEquals(operation,rejected.get("blockingOperationId"));assertEquals(0,preflight.get());
    }
    @Test void originalEvidenceCanAdmitANewSeparatelyConfirmedOperationWithoutChangingOldHistory() throws Exception {
        String operation=id(),next=id();Map<String,String> fields=RenewalProtocolTest.fields();RemoteRenewalJournal journal=journal();
        journal.submit(operation,RenewalProtocolTest.hash('a'),"session-admin",()->new RemoteRenewalJournal.Prepared(fields,()->{throw new Failure(Reason.UNKNOWN);}),RemoteRenewalJournalTest::unknown);
        Map<String,String> before=hashes(temporary.resolve("journal").resolve(operation));Map<String,String> nextFields=new HashMap<>(fields);
        nextFields.put("previousBindingGeneration","5");nextFields.put("bindingGeneration","6");nextFields.put("previousCertificateSha256",fields.get("certificateSha256"));nextFields.put("certificateSha256",RenewalProtocolTest.hash('f'));
        assertEquals("APPLIED",journal.submit(next,RenewalProtocolTest.hash('b'),"session-admin",()->new RemoteRenewalJournal.Prepared(nextFields,()->RenewalProtocolTest.applied(next,nextFields)),value->RenewalProtocolTest.applied(value,fields)).get("state"));
        assertEquals(before,hashes(temporary.resolve("journal").resolve(operation)));
    }
    @Test void persistentBoundariesNeverResumeAWriterOrInventCompletion() throws Exception {
        for(String boundary:List.of("operation-created","request","request-complete","prepared","submitted","writer-returned","result","result-complete")) {
            Path root=temporary.resolve(boundary);String operation=id();Map<String,String> fields=RenewalProtocolTest.fields();AtomicInteger writes=new AtomicInteger(),reads=new AtomicInteger();
            RemoteRenewalJournal journal=new RemoteRenewalJournal(root,name->{if(boundary.equals(name)) {throw new IOException("INJECTED");}});
            assertThrows(IOException.class,()->journal.submit(operation,RenewalProtocolTest.hash('a'),"session-admin",()->new RemoteRenewalJournal.Prepared(fields,()->{writes.incrementAndGet();return RenewalProtocolTest.applied(operation,fields);}),RemoteRenewalJournalTest::unknown));
            Map<String,String> result=new RemoteRenewalJournal(root).original(operation,value->{reads.incrementAndGet();return writes.get()==1?RenewalProtocolTest.applied(value,fields):unknown(value);});
            boolean applied=List.of("writer-returned","result-complete").contains(boundary);
            assertEquals(applied?"APPLIED":"UNKNOWN",result.get("state"),boundary);
            assertTrue(writes.get()<=1);if(boundary.equals("result")) { assertEquals(0,reads.get()); }
            assertThrows(Exception.class,()->new RemoteRenewalJournal(root).submit(operation,RenewalProtocolTest.hash('a'),"session-admin",()->{throw new AssertionError("never resume");},RemoteRenewalJournalTest::unknown));
        }
    }
    @Test void missingOrDamagedOriginalEvidenceRemainsUnknownWithoutRepair() throws Exception {
        String operation=id();Map<String,String> fields=RenewalProtocolTest.fields();RemoteRenewalJournal journal=journal();
        journal.submit(operation,RenewalProtocolTest.hash('a'),"session-admin",()->new RemoteRenewalJournal.Prepared(fields,()->RenewalProtocolTest.applied(operation,fields)),RemoteRenewalJournalTest::unknown);
        Path marker=temporary.resolve("journal").resolve(operation).resolve("result-complete");Files.move(marker,temporary.resolve("retained-original-marker"));
        assertEquals("UNKNOWN",journal().original(operation,value->{throw new AssertionError("do not reconstruct a damaged cache");}).get("state"));assertFalse(Files.exists(marker));
    }
    @Test void noJournalReadDoesNotCreateFilesAndSymlinkOrMalformedIdDoesNotReachCallbacks() throws Exception {
        assertEquals("UNKNOWN",journal().original(id(),value->{throw new AssertionError();}).get("state"));assertFalse(Files.exists(temporary.resolve("journal")));
        assertThrows(Exception.class,()->journal().original("../key",RemoteRenewalJournalTest::unknown));
        Path outside=temporary.resolve("outside");Files.createDirectory(outside);Files.createSymbolicLink(temporary.resolve("journal"),outside);
        assertThrows(Exception.class,()->journal().submit(id(),RenewalProtocolTest.hash('a'),"admin",()->{throw new AssertionError();},RemoteRenewalJournalTest::unknown));
        try(var files=Files.list(outside)) { assertEquals(0,files.count()); }
    }
    @Test void concurrentInstancesCannotDispatchTheSameUuidTwice() throws Exception {
        String operation=id();Map<String,String> fields=RenewalProtocolTest.fields();AtomicInteger writes=new AtomicInteger();CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        ExecutorService threads=Executors.newFixedThreadPool(2);
        try {
            Future<?> first=threads.submit(()->{try {return journal().submit(operation,RenewalProtocolTest.hash('a'),"session-admin",()->new RemoteRenewalJournal.Prepared(fields,()->{writes.incrementAndGet();entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));return RenewalProtocolTest.applied(operation,fields);}),RemoteRenewalJournalTest::unknown);}catch(Exception failure){throw new RuntimeException(failure);}});
            assertTrue(entered.await(5,TimeUnit.SECONDS));Future<?> duplicate=threads.submit(()->assertThrows(Exception.class,()->journal().submit(operation,RenewalProtocolTest.hash('a'),"session-admin",()->{throw new AssertionError();},RemoteRenewalJournalTest::unknown)));
            release.countDown();first.get(5,TimeUnit.SECONDS);duplicate.get(5,TimeUnit.SECONDS);assertEquals(1,writes.get());
        } finally {release.countDown();threads.shutdownNow();assertTrue(threads.awaitTermination(5,TimeUnit.SECONDS));}
    }
}
