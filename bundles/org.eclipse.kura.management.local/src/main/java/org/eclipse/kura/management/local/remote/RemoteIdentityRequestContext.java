package org.eclipse.kura.management.local.remote;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.UUID;

/** A correlation namespace, never an authorization credential or an agent dependency. */
public final class RemoteIdentityRequestContext {
    // The file is created once per Kura data directory. Do not let a second local
    // request observe the interval between CREATE_NEW and force() of its contents.
    private static final Object PUBLICATION = new Object();
    private static final String MAGIC="yofc.kura.remote-request-context.v1\n";
    private final Path data;
    private final Path file;

    public RemoteIdentityRequestContext(Path data) {
        this.data=data.toAbsolutePath().normalize();
        this.file=this.data.resolve("management-enrollment-context-v1");
    }

    private PosixFileAttributes parent() throws IOException {
        var attributes=Files.readAttributes(this.data,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || !attributes.permissions().equals(PosixFilePermissions.fromString("rwx------"))) {
            throw new IOException("REQUEST_CONTEXT_UNAVAILABLE");
        }
        return attributes;
    }

    /** Missing context is observed without creating a directory, lock or file. */
    public String read() throws IOException {
        synchronized (PUBLICATION) {
            return readContext();
        }
    }

    private String readContext() throws IOException {
        var parent=parent();
        try (FileChannel channel=FileChannel.open(this.file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
            var before=Files.readAttributes(this.file,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if (!before.isRegularFile() || !before.owner().equals(parent.owner()) || !before.group().equals(parent.group())
                    || !before.permissions().equals(PosixFilePermissions.fromString("rw-------")) || before.size()>128
                    || ((Number)Files.getAttribute(this.file,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue()!=1) {
                throw new IOException("REQUEST_CONTEXT_UNAVAILABLE");
            }
            ByteBuffer bytes=ByteBuffer.allocate(129);
            while (bytes.hasRemaining() && channel.read(bytes)!=-1) { }
            var after=Files.readAttributes(this.file,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if (before.fileKey()==null || !before.fileKey().equals(after.fileKey())
                    || before.size()!=after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || bytes.position()!=before.size()) { throw new IOException("REQUEST_CONTEXT_UNAVAILABLE"); }
            String value=new String(bytes.array(),0,bytes.position(),StandardCharsets.US_ASCII);
            if (!value.startsWith(MAGIC) || !value.endsWith("\n")) { throw new IOException("REQUEST_CONTEXT_UNAVAILABLE"); }
            String id=value.substring(MAGIC.length(),value.length()-1);
            if (!valid(id)) { throw new IOException("REQUEST_CONTEXT_UNAVAILABLE"); }
            return id;
        } catch (NoSuchFileException missing) {
            if (Files.notExists(this.file,LinkOption.NOFOLLOW_LINKS)) { return null; }
            throw missing;
        }
    }

    /** First authorized CSR submission creates only this immutable public correlation metadata. */
    public String requireOrCreate(String id) throws IOException {
        synchronized (PUBLICATION) {
            return publish(id);
        }
    }

    private String publish(String id) throws IOException {
        if (!valid(id)) { throw new IllegalArgumentException("INVALID_ARGUMENT"); }
        String existing=readContext();
        if (existing!=null) { return require(id,existing); }
        byte[] bytes=(MAGIC+id+"\n").getBytes(StandardCharsets.US_ASCII);
        try (FileChannel channel=FileChannel.open(this.file,
                Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
            ByteBuffer buffer=ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) { channel.write(buffer); }
            channel.force(true);
        } catch (FileAlreadyExistsException raced) {
            return require(id,readContext());
        }
        try (FileChannel directory=FileChannel.open(this.data,StandardOpenOption.READ)) { directory.force(true); }
        return require(id,readContext());
    }

    public String require(String id) throws IOException {
        if (!valid(id)) { throw new IllegalArgumentException("INVALID_ARGUMENT"); }
        return require(id,read());
    }

    private static String require(String expected,String actual) throws IOException {
        if (!expected.equals(actual)) { throw new IOException("REQUEST_CONTEXT_MISMATCH"); }
        return actual;
    }

    private static boolean valid(String id) {
        if (id==null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) { return false; }
        return UUID.fromString(id).toString().equals(id);
    }
}
