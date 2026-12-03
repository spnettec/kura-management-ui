/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.web.server.keybackup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import com.google.gson.JsonObject;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyAdmission;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyGeneration;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyHandoff;
import org.eclipse.kura.web.shared.model.GwtGatewayKeyResult;

/** Admission shared by the three Core-owned GWT senders. Cross-UID recovery is a separate gate. */
public final class GatewayKeyWorkflowAdmission {
    public enum Kind { LEGACY, GENERATION, HANDOFF }
    /** Positive original non-admission, never key-operation success or an old-ID resend permit. */
    public static final class NotDispatched extends IOException {
        private static final long serialVersionUID = 1L;
        private final Kind kind;
        private final JsonObject request;
        private final boolean closed;
        NotDispatched(Kind kind,JsonObject request) { this(kind,request,false); }
        NotDispatched(Kind kind,JsonObject request,boolean closed) { super(closed?"ORIGINAL_ADMISSION_CLOSED":"ADMISSION_BLOCKED"); this.kind=kind; this.request=request.deepCopy(); this.closed=closed; }
        private String state(){return closed?"NOT_ADMITTED":"NOT_DISPATCHED";}
        private String source(){return closed?"ROOT_ADMISSION_CLOSED":"SERVER_NO_DISPATCH";}
        private String error(){return closed?"ORIGINAL_ADMISSION_CLOSED":"ADMISSION_BLOCKED";}
        private String text(String key) { return GatewayKeyProtocol.string(this.request,key); }
        public GwtGatewayKeyResult legacyResult() {
            GwtGatewayKeyResult r=new GwtGatewayKeyResult(); r.state=state(); r.resultSource=source(); r.error=error();
            r.operationId=text("operationId"); r.action=text("action"); if (this.request.has("expectedKeySha256")) { r.keySha256=text("expectedKeySha256"); } return r;
        }
        public GwtGatewayKeyGeneration generationResult() {
            GwtGatewayKeyGeneration r=new GwtGatewayKeyGeneration(); r.state=state(); r.resultSource=source(); r.error=error();
            r.operationId=text("operationId"); r.action=text("action");
            if (this.request.has("preparationId")) { r.preparationId=text("preparationId"); r.ringSha256=text("expectedRingSha256"); r.backupSha256=text("backupSha256"); }
            else { JsonObject source=this.request.getAsJsonObject("expectedSource"); r.sourceKeySha256=GatewayKeyProtocol.string(source,"keySha256");
                r.sourceRingSha256=source.get("ringSha256").isJsonNull()?null:GatewayKeyProtocol.string(source,"ringSha256"); }
            return r;
        }
        public GwtGatewayKeyHandoff handoffResult() {
            GwtGatewayKeyHandoff r=new GwtGatewayKeyHandoff(); r.state=state(); r.resultSource=source(); r.error=error();
            r.scope="ORIGINAL_AUTHORIZATION_ONLY"; r.handoffId=text("handoffId"); r.operator=text("operator");
            r.preparationId=text("preparationId"); r.verificationId=text("verificationId"); r.publicationId=text("publicationId"); r.startOperationId=text("startOperationId");
            r.ringSha256=text("expectedRingSha256"); r.cohortSha256=text("expectedCohortSha256"); return r;
        }
    }
    private static final ConcurrentHashMap<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    private static final ThreadLocal<GatewayKeyWorkflowAdmission> ACTIVE = new ThreadLocal<>();
    private final Path data;
    private final GatewayKeyJournal.OriginalReader legacy;
    private final GatewayKeyGenerationJournal.Caller generation;
    private final GatewayKeyHandoffJournal.Caller handoff;
    private final GatewayKeySenderAdmission sender;
    private final GatewayKeyArchiveCatalog archives;

    GatewayKeyWorkflowAdmission(Path data, GatewayKeyJournal.OriginalReader legacy,
            GatewayKeyGenerationJournal.Caller generation, GatewayKeyHandoffJournal.Caller handoff) {
        this(data,legacy,generation,handoff,null,false);
    }
    public GatewayKeyWorkflowAdmission(Path data, GatewayKeyJournal.OriginalReader legacy,
            GatewayKeyGenerationJournal.Caller generation, GatewayKeyHandoffJournal.Caller handoff, GatewayKeySenderAdmission sender) {
        this(data,legacy,generation,handoff,sender,true);
    }
    private GatewayKeyWorkflowAdmission(Path data, GatewayKeyJournal.OriginalReader legacy,
            GatewayKeyGenerationJournal.Caller generation, GatewayKeyHandoffJournal.Caller handoff, GatewayKeySenderAdmission sender,boolean production) {
        this(data,legacy,generation,handoff,sender,production,new GatewayKeyArchiveCatalog(data));
    }
    GatewayKeyWorkflowAdmission(Path data,GatewayKeyJournal.OriginalReader legacy,GatewayKeyGenerationJournal.Caller generation,
            GatewayKeyHandoffJournal.Caller handoff,GatewayKeySenderAdmission sender,GatewayKeyArchiveCatalog archives){
        this(data,legacy,generation,handoff,sender,true,archives);
    }
    private GatewayKeyWorkflowAdmission(Path data,GatewayKeyJournal.OriginalReader legacy,GatewayKeyGenerationJournal.Caller generation,
            GatewayKeyHandoffJournal.Caller handoff,GatewayKeySenderAdmission sender,boolean production,GatewayKeyArchiveCatalog archives){
        if (!data.isAbsolute()) { throw new IllegalArgumentException(); }
        if (production && sender==null) { throw new IllegalArgumentException(); }
        this.data = data.normalize(); this.legacy = legacy; this.generation = generation; this.handoff = handoff;
        this.sender=sender;this.archives=archives;if(archives==null||!archives.sameDirectory(this.data))throw new IllegalArgumentException();
    }
    public org.eclipse.kura.web.shared.model.GwtGatewayKeyArchivePage listArchives(String operator,String cursor)throws Exception{
        requireArchiveOperator(operator);if(!org.eclipse.kura.web.shared.util.GatewayKeyArchiveInputs.cursor(cursor))throw new IllegalArgumentException();
        return readLocked(()->this.archives.list(operator,cursor));
    }
    public org.eclipse.kura.web.shared.model.GwtGatewayKeyArchive reviewArchive(String kind,String id,String operator)throws Exception{
        requireArchiveOperator(operator);requireArchiveSelector(kind,id);
        return readLocked(()->{if("NOT_DISPATCHED".equals(kind))requireNoOwningIntent(id);return this.archives.review(kind,id,operator);});
    }
    public org.eclipse.kura.web.shared.model.GwtGatewayKeyArchive archiveRecord(String kind,String id,String operator,String expectedReview,boolean continuation)throws Exception{
        requireArchiveOperator(operator);requireArchiveSelector(kind,id);GatewayKeyProtocol.hash(expectedReview);
        return locked(()->{if("NOT_DISPATCHED".equals(kind))requireNoOwningIntent(id);return this.archives.archive(kind,id,operator,expectedReview,continuation);});
    }
    private static void requireArchiveSelector(String kind,String id){GatewayKeyProtocol.id(id);if(!org.eclipse.kura.web.shared.util.GatewayKeyArchiveInputs.kind(kind))throw new IllegalArgumentException();}
    private static void requireArchiveOperator(String operator){
        if(operator==null||operator.isBlank()||operator.getBytes(StandardCharsets.UTF_8).length>128||operator.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException();
    }

    /** Existing IDs reach only their journal's original-read branch, even while another sender is unresolved. */
    public <T> T submit(Kind kind, String id, Callable<T> originalOrFirstWriter) throws Exception {
        return submitMetadata(kind,id,null,null,null,originalOrFirstWriter);
    }
    public <T> T submit(Kind kind,String id,JsonObject request,String operator,Callable<T> originalOrFirstWriter) throws Exception {
        return submitMetadata(kind,id,GatewayKeyNoDispatchJournal.metadata(kind,request,operator),request,operator,originalOrFirstWriter);
    }
    private <T> T submitMetadata(Kind kind,String id,JsonObject metadata,JsonObject request,String operator,Callable<T> originalOrFirstWriter) throws Exception {
        GatewayKeyProtocol.id(id);
        return locked(() -> {
            GatewayKeyNoDispatchJournal receipts=new GatewayKeyNoDispatchJournal(this.data.toRealPath());
            // Validate the whole bounded inventory before any new mutation; a torn slot also consumes its ID.
            receipts.list(); NotDispatched denied=receiptLocked(kind,id,null);
            if (denied!=null) {
                if (metadata!=null && !denied.request.equals(metadata)) { throw new IOException("CONFLICT"); }
                throw denied;
            }
            boolean first=!Files.exists(intent(kind,id),LinkOption.NOFOLLOW_LINKS);
            if (first) {
                try {
                    requireOtherSendersSettled(kind);
                    if (metadata!=null && kind==Kind.GENERATION) { new GatewayKeyGenerationJournal(this.data.resolve("gateway-key-generations")).requireSettled(this.generation); }
                    if (metadata!=null && kind==Kind.HANDOFF) { new GatewayKeyHandoffJournal(this.data.resolve("gateway-key-handoffs")).requireSettled(this.handoff); }
                }
                catch (Exception blocked) {
                    if (metadata==null) { throw blocked; }
                    // The callback has not run and the new local tombstone will forbid every late copy.
                    // Also refuse to conceal a Root UUID that predates this sender's inventory.
                    requireNoOwningIntent(id);
                    requireMissingOriginal(kind,id);
                    throw recordRefusal(receipts, kind, id, metadata, request, operator, false);
                }
            }
            if(first && this.sender!=null) {
                if(request==null) { throw new IOException("ADMISSION_METADATA_REQUIRED"); }
                try { return this.sender.submit(kind,id,request,operator,originalOrFirstWriter); }
                catch(GatewayKeySenderAdmission.NotAdmitted rootDenied) {
                    // Root durably refused intake and this key-journal callback never ran.
                    requireNoOwningIntent(id);requireMissingOriginal(kind,id);
                    throw recordRefusal(receipts, kind, id, metadata, request, operator, true);
                }
            }
            return originalOrFirstWriter.call();
        });
    }

    private NotDispatched recordRefusal(GatewayKeyNoDispatchJournal receipts, Kind kind, String id,
            JsonObject metadata, JsonObject request, String operator, boolean rootRefused) throws Exception {
        try {
            return receipts.record(kind, id, metadata);
        } catch (GatewayKeyNoDispatchJournal.Capacity full) {
            if (this.sender == null) { throw full; }
            if (!rootRefused) { this.sender.refuseFresh(kind, id, request, operator); }
            requireMissingOriginal(kind, id);
            this.sender.retainClosed(kind, id, operator, new JsonObject());
            return new NotDispatched(kind, metadata, true);
        }
    }
    public NotDispatched originalReceipt(Kind kind,String id,String operator) throws Exception {
        GatewayKeyProtocol.id(id); return readLocked(() -> receiptLocked(kind,id,operator));
    }
    public List<GwtGatewayKeyAdmission> senderAdmissions(String operator) throws Exception {
        if (this.sender == null) { throw new IOException("UNAVAILABLE"); }
        List<String> ids = readLocked(this.sender::operationIds);
        int active = 0;
        for (String id : ids) {
            if (!readLocked(() -> this.sender.archived(id)) && ++active > GatewayKeySenderAdmission.MAX_ACTIVE) {
                throw new IOException("CAPACITY");
            }
        }
        List<GwtGatewayKeyAdmission> rows = new ArrayList<>();
        // Yield between Root lookups so a long reservation list cannot hold up
        // archive and original-operation reads. Closing a reservation rechecks
        // every condition under the writer lock.
        for (String id : ids) {
            GwtGatewayKeyAdmission row = readLocked(() -> readSenderAdmission(operator, id));
            if (row != null) { rows.add(row); }
        }
        return rows;
    }

    private GwtGatewayKeyAdmission readSenderAdmission(String operator, String id) throws Exception {
        GwtGatewayKeyAdmission row = this.sender.view(id, operator);
        if (row == null || !row.closeAllowed) { return row; }
        try {
            Kind kind = Kind.valueOf(row.kind);
            if (receiptLocked(kind, id, operator) != null) { row.closeAllowed = false; }
            else {
                retainedFiles(kind, id, this.sender.metadata(kind, id, operator));
                requireMissingOriginal(kind, id);
            }
        } catch (Exception failure) { row.closeAllowed = false; }
        return row;
    }
    public void closeSenderAdmission(Kind kind,String id,String operator) throws Exception {
        if(this.sender==null) { throw new IOException("UNAVAILABLE"); }
        locked(()->{
            JsonObject expected=this.sender.metadata(kind,id,operator);JsonObject files=retainedFiles(kind,id,expected);
            requireMissingOriginal(kind,id);
            JsonObject metadata=this.sender.close(kind,id,operator);
            if(!expected.equals(metadata))throw new IOException("CONFLICT");
            if(files!=null){
                if(new GatewayKeyNoDispatchJournal(this.data.toRealPath()).read(id)!=null)throw new IOException("CONFLICT");
                requireMissingOriginal(kind,id);this.sender.retainClosed(kind,id,operator,files);return null;
            }
            NotDispatched previous=receiptLocked(kind,id,operator);
            if (previous == null) {
                GatewayKeyNoDispatchJournal receipts = new GatewayKeyNoDispatchJournal(this.data.toRealPath());
                try {
                    receipts.record(kind, id, metadata);
                } catch (GatewayKeyNoDispatchJournal.Capacity full) {
                    this.sender.retainClosed(kind, id, operator, new JsonObject());
                }
            }
            else if(!previous.request.equals(metadata)) { throw new IOException("CONFLICT"); }
            return null;
        });
    }
    public List<NotDispatched> receipts(Kind kind,String operator) throws Exception {
        return readLocked(() -> {
            List<NotDispatched> result=new ArrayList<>();
            for (NotDispatched receipt:new GatewayKeyNoDispatchJournal(this.data.toRealPath()).list()) {
                String id=receipt.text(receipt.kind==Kind.HANDOFF?"handoffId":"operationId");
                if (receipt.kind==kind && (operator==null || operator.equals(receipt.text("operator")))) { result.add(receiptLocked(kind,id,operator)); }
            }
            if(this.sender!=null)for(var row:this.sender.retained(operator)){
                if(kind==Kind.valueOf(row.kind)){NotDispatched receipt=closedReceipt(kind,row.operationId,operator);if(receipt!=null)result.add(receipt);}
            }
            return result;
        });
    }
    /** Metadata only. HTTP callers must provide the existing ADMIN and XSRF checks. */
    public JsonObject archiveNoDispatch(Kind kind,String id,String operator) throws Exception {
        GatewayKeyProtocol.id(id);
        return locked(()->{
            NotDispatched receipt=receiptLocked(kind,id,operator);
            if(receipt==null || receipt.closed)throw new IOException("NOT_FOUND");
            requireNoOwningIntent(id);
            if(Files.exists(this.data.resolve("gateway-key-admissions").resolve(id),LinkOption.NOFOLLOW_LINKS))
                return new GatewayKeyPrivateArchive(this.data.toRealPath()).archive(GatewayKeyPrivateArchive.Kind.NOT_DISPATCHED,id,false);
            GatewayKeyNoDispatchJournal journal=new GatewayKeyNoDispatchJournal(this.data.toRealPath());
            return new GatewayKeyNoDispatchArchive(this.data.toRealPath()).archive(id,journal.original(id));
        });
    }
    /** Existing ADMIN/XSRF admission belongs to the HTTP caller; all effects here are metadata only. */
    public JsonObject archiveHistory(String kind,String id,String operator,boolean preview,boolean continueMetadata)throws Exception{
        GatewayKeyProtocol.id(id);GatewayKeyPrivateArchive.Kind type=GatewayKeyPrivateArchive.Kind.valueOf(kind);
        if(operator==null||operator.isBlank()||preview&&continueMetadata)throw new IllegalArgumentException();
        return locked(()->{
            GatewayKeyPrivateArchive history=new GatewayKeyPrivateArchive(this.data.toRealPath());
            if(!operator.equals(GatewayKeyProtocol.string(history.metadata(type,id),"operator")))throw new IOException("FORBIDDEN");
            return preview?history.preview(type,id):history.archive(type,id,continueMetadata);
        });
    }
    private NotDispatched receiptLocked(Kind kind,String id,String operator) throws Exception {
        NotDispatched receipt=new GatewayKeyNoDispatchJournal(this.data.toRealPath()).read(id);
        if (receipt==null) { return closedReceipt(kind,id,operator); }
        // Never let a denial receipt conceal a dispatched or damaged owning intent, even of another kind.
        requireNoOwningIntent(id);
        if (receipt.kind!=kind || (operator!=null && !operator.equals(receipt.text("operator")))) { throw new IOException("CONFLICT"); }
        return receipt;
    }
    private JsonObject retainedFiles(Kind kind,String id,JsonObject metadata) throws Exception {
        try{requireNoOwningIntent(id);return null;}
        catch(IOException owning){return GatewayKeyRetainedIntent.snapshot(this.data,kind,id,metadata);}
    }
    private NotDispatched closedReceipt(Kind kind,String id,String operator) throws Exception {
        if(this.sender==null)return null;JsonObject metadata=this.sender.closed(kind,id,operator);
        if(metadata==null)return null;
        if(new GatewayKeyNoDispatchJournal(this.data.toRealPath()).read(id)!=null)throw new IOException("CONFLICT");
        requireMissingOriginal(kind,id);return new NotDispatched(kind,metadata,true);
    }
    /** Journal history may ignore only a positively closed original under this exact common lock. */
    static boolean closedOriginal(Kind kind,String id) throws Exception {
        GatewayKeyWorkflowAdmission current=ACTIVE.get();return current!=null && current.closedReceipt(kind,id,null)!=null;
    }
    private void requireNoOwningIntent(String id) throws IOException {
        for (Kind candidate:Kind.values()) {
            Path slot=intent(candidate,id), directory=slot.getParent();
            try {
                PosixFileAttributes a=Files.readAttributes(directory,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if (!a.isDirectory() || !a.owner().equals(Files.getOwner(this.data,LinkOption.NOFOLLOW_LINKS))
                        || !a.permissions().equals(PosixFilePermissions.fromString("rwx------"))) { throw new IOException("UNSAFE_JOURNAL"); }
            } catch (java.nio.file.NoSuchFileException missing) { continue; }
            try { Files.readAttributes(slot,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS); }
            catch (java.nio.file.NoSuchFileException missing) { continue; }
            // Access errors propagate instead of being treated as Files.exists == false.
            throw new IOException("UNSAFE_JOURNAL");
        }
    }
    private <T> T locked(Callable<T> action) throws Exception {
        return locked(action,false);
    }
    private <T> T readLocked(Callable<T> action) throws Exception {
        return locked(action,true);
    }
    private <T> T locked(Callable<T> action,boolean readOnly) throws Exception {
        Path canonical = this.data.toRealPath();
        ReentrantLock local = LOCKS.computeIfAbsent(canonical, ignored -> new ReentrantLock(true));
        // Do not open a second FD in this JVM: closing it could release the first POSIX lock.
        // Queue simultaneous page reads before opening any descriptor. On a
        // cold Main, a reservation lookup and archive proof can both be ahead
        // of the next read. Writes and cross-process locks remain nonblocking.
        if (local.isHeldByCurrentThread()
                || !(readOnly ? local.tryLock(3,TimeUnit.SECONDS) : local.tryLock())) { throw new IOException("BUSY"); }
        try {
            PosixFileAttributes directory = Files.readAttributes(this.data, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!directory.isDirectory()) { throw new IOException("UNSAFE_JOURNAL"); }
            Path lock = this.data.resolve(".gateway-key-admission.lock");
            try (FileChannel file = FileChannel.open(lock, Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))); FileLock guard = file.tryLock()) {
                if (guard == null) { throw new IOException("BUSY"); }
                PosixFileAttributes info = Files.readAttributes(lock, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!info.isRegularFile() || info.size() != 0 || !info.owner().equals(directory.owner())
                        || !info.permissions().equals(PosixFilePermissions.fromString("rw-------"))
                        || ((Number)Files.getAttribute(lock,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue() != 1) { throw new IOException("UNSAFE_JOURNAL"); }
                if(ACTIVE.get()!=null)throw new IOException("BUSY");ACTIVE.set(this);
                try{return action.call();}finally{ACTIVE.remove();}
            }
        } finally { local.unlock(); }
    }

    private Path intent(Kind kind, String id) {
        switch (kind) {
            case LEGACY: return this.data.resolve("gateway-key-operations").resolve(id);
            case GENERATION: return this.data.resolve("gateway-key-generations").resolve(id+".json");
            case HANDOFF: return this.data.resolve("gateway-key-handoffs").resolve(id+".json");
            default: throw new IllegalArgumentException();
        }
    }
    private void requireMissingOriginal(Kind kind,String id) throws Exception {
        boolean missing;
        if (kind==Kind.LEGACY) {
            GwtGatewayKeyResult value=this.legacy.read(id);
            missing=value!=null && value.originalNotRecorded && id.equals(value.operationId) && "UNKNOWN".equals(value.state) && "NOT_FOUND".equals(value.error);
        } else if (kind==Kind.GENERATION) {
            GwtGatewayKeyGeneration value=this.generation.call(GatewayKeyGenerationProtocol.read(id));
            missing=value!=null && value.originalNotRecorded && id.equals(value.operationId) && "UNKNOWN".equals(value.state) && "NOT_FOUND".equals(value.error);
        } else {
            GwtGatewayKeyHandoff value=this.handoff.call(GatewayKeyHandoffProtocol.read(id,false));
            missing=value!=null && value.originalNotRecorded && id.equals(value.handoffId) && "UNKNOWN".equals(value.state) && "ROOT_ORIGINAL".equals(value.resultSource)
                    && value.error==null && value.operator==null && value.preparationId==null && value.token==null;
        }
        if (!missing) { throw new IOException("UNRESOLVED_OPERATION"); }
    }
    private void requireOtherSendersSettled(Kind kind) throws Exception {
        // Each journal checks its own history inside its first-dispatch branch. Preserve that branch's
        // durable local preflight rejection, rather than replacing it with an unrecorded UNKNOWN.
        if (kind != Kind.LEGACY) { new GatewayKeyJournal(this.data.resolve("gateway-key-operations")).requireSettled(this.legacy); }
        if (kind != Kind.GENERATION) { new GatewayKeyGenerationJournal(this.data.resolve("gateway-key-generations")).requireSettled(this.generation); }
        if (kind != Kind.HANDOFF) { new GatewayKeyHandoffJournal(this.data.resolve("gateway-key-handoffs")).requireSettled(this.handoff); }
    }
}
