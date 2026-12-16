package io.github.mekhontsev.magicdesk.hosted;

import android.net.LocalSocket;
import android.os.ParcelFileDescriptor;
import io.github.mekhontsev.magicdesk.documents.GuestFileChannel;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Session-scoped file descriptors opened by the guest, without a host-root path resolver. */
public final class GuestFileBridge implements Closeable {
    private final HostedUnixListener listener;
    private final java.net.ServerSocket loopback;
    private final GuestFileChannel channel;

    public GuestFileBridge(String endpoint, String secret) throws IOException {
        this(endpoint, secret, false);
    }

    /** Byte-only imports across app UIDs; descriptor export retains Unix admission. */
    public static GuestFileBridge loopback(String secret) throws IOException {
        return new GuestFileBridge("", secret, true);
    }

    public String endpoint() {
        if (loopback == null) throw new IllegalStateException("Not a loopback file channel");
        return "tcp:" + loopback.getLocalPort();
    }

    private GuestFileBridge(String endpoint, String secret, boolean tcp) throws IOException {
        channel = new GuestFileChannel(secret);
        listener = endpoint.isEmpty() ? null : new HostedUnixListener(endpoint);
        loopback = tcp ? new java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1")) : null;
        if (listener != null || loopback != null) {
            try { new Thread(this::accept, "GuestFiles-admission").start(); }
            catch (RuntimeException | Error failure) { closeListeners(); throw failure; }
        }
    }

    private void accept() {
        try {
            while (!channel.closed()) {
                boolean admitted = loopback != null ? acceptPeer(loopback.accept()) : acceptPeer(listener.accept());
                if (admitted) return;
            }
        } catch (IOException failure) { channel.failed(failure); }
        finally { closeListeners(); }
    }

    private boolean acceptPeer(java.net.Socket candidate) {
        try {
            candidate.setTcpNoDelay(true);
            return channel.admit(ParcelFileDescriptor.fromSocket(candidate));
        } catch (IOException rejected) { return false; }
        finally { try { candidate.close(); } catch (IOException ignored) { } }
    }

    private boolean acceptPeer(LocalSocket candidate) {
        try { return channel.admit(ParcelFileDescriptor.dup(candidate.getFileDescriptor())); }
        catch (IOException rejected) { return false; }
        finally { try { candidate.close(); } catch (IOException ignored) { } }
    }

    public void offer(ParcelFileDescriptor descriptor) {
        if (listener != null || loopback != null) { HostedSocketAdmission.discard(descriptor); throw new IllegalStateException("Local admission owns this bridge"); }
        channel.offer(descriptor);
    }

    public void awaitReady() throws IOException { channel.awaitReady(); }

    public String directory() throws IOException { return request(6, ".", null); }
    public void mkdir(String relative) throws IOException { request(3, relative, null); }
    public void remove(String relative) throws IOException { request(5, relative, null); }
    public void put(String relative, ParcelFileDescriptor file) throws IOException {
        if (file == null) throw new IOException("Missing import source");
        request(4, relative, file);
    }

    private String request(int operation, String path, ParcelFileDescriptor file) throws IOException {
        byte[] encoded = path.getBytes(StandardCharsets.UTF_8);
        if (encoded.length == 0 || encoded.length > 4096 || path.indexOf('\0') >= 0)
            throw new IOException("Invalid import path");
        long size = file == null ? 0 : importSize(file.getStatSize());
        return channel.exchange(socket -> {
            var output = new DataOutputStream(socket.getOutputStream());
            output.writeByte(operation); output.writeInt(encoded.length); output.write(encoded);
            var input = new java.io.DataInputStream(socket.getInputStream());
            if (file != null) {
                output.writeLong(size);
                if (input.readUnsignedByte() != 0) throw new GuestFileChannel.Rejected("Cannot create imported file");
                sendFileBody(output, file, size);
            }
            if (input.readUnsignedByte() != 0) throw new GuestFileChannel.Rejected("File operation failed");
            if (operation != 6) return "";
            int length = input.readInt();
            if (length <= 0 || length > 4096) throw new IOException("Invalid import directory");
            byte[] value = new byte[length]; input.readFully(value);
            String directory = new String(value, StandardCharsets.UTF_8);
            if (!directory.startsWith("/") || directory.indexOf('\0') >= 0) throw new IOException("Invalid import directory");
            return directory;
        });
    }

    private static long importSize(long size) throws IOException {
        if (size < 0 || size > 128L * 1024 * 1024) throw new IOException("Invalid import size");
        return size;
    }

    private void sendFileBody(DataOutputStream output, ParcelFileDescriptor source, long size) throws IOException {
        try (var input = new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(source.getFileDescriptor()))) {
            byte[] bytes = new byte[65536];
            long remaining = size;
            while (remaining > 0) {
                if (channel.closed()) throw new IOException("File exchange closed");
                int count = input.read(bytes, 0, (int)Math.min(remaining, bytes.length));
                if (count < 0) throw new IOException("Incomplete guest file transfer");
                output.write(bytes, 0, count); remaining -= count;
            }
            if (input.read() != -1) throw new IOException("Imported file grew during transfer");
        }
    }

    ParcelFileDescriptor open(String path) throws IOException {
        if (loopback != null) throw new IOException("Descriptor export requires Unix admission");
        byte[] encoded = path.getBytes(StandardCharsets.UTF_8);
        if (!path.startsWith("/") || path.indexOf('\0') >= 0 || encoded.length > 4096)
            throw new IOException("Invalid guest file path");
        return channel.exchange(socket -> {
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            output.writeByte(1);
            output.writeInt(encoded.length);
            output.write(encoded);
            return socket.receiveFile();
        });
    }

    String importFile(ParcelFileDescriptor source, byte[] encoded, long size) throws IOException {
        return channel.exchange(socket -> {
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            output.writeByte(2);
            output.writeInt(encoded.length); output.write(encoded);
            output.writeLong(size);
            sendFileBody(output, source, size);
            var response = new java.io.DataInputStream(socket.getInputStream());
            if (response.readUnsignedByte() != 0) throw new IOException("Guest rejected file import");
            int length = response.readInt();
            if (length <= 0 || length > 4096) throw new IOException("Invalid guest import receipt");
            byte[] path = new byte[length]; response.readFully(path);
            String value = new String(path, StandardCharsets.UTF_8);
            if (!value.startsWith("/") || value.indexOf('\0') >= 0) throw new IOException("Invalid guest import path");
            try { return new java.net.URI("file", null, value, null).toASCIIString(); }
            catch (java.net.URISyntaxException error) { throw new IOException("Invalid guest file URI", error); }
        });
    }

    /** One entry of a helper started with {@code --documents}; times are milliseconds. */
    public record Document(String name, char type, long size, long modified, boolean writable) {
        public boolean directory() { return type == 'd'; }
        public boolean regular() { return type == 'f'; }
    }

    /** Open modes of {@link #openDocument}, as Android's "r", "w"/"wt", "wa", "rw" and "rwt". */
    public static final int READ = 0, WRITE_TRUNCATE = 1, WRITE_APPEND = 2, READ_WRITE = 3, READ_WRITE_TRUNCATE = 4;

    private interface DocumentExchange<T> {
        T exchange(DataOutputStream output, java.io.DataInputStream input, GuestFileChannel.Connection socket) throws IOException;
    }

    /** The guest user's home directory. */
    public String home() throws IOException {
        return document(13, "~", (output, input, socket) -> {
            status(input.readUnsignedByte(), "Cannot resolve the home directory");
            String home = readPath(input);
            if (!home.startsWith("/")) throw new IOException("Invalid home directory");
            return home;
        });
    }

    /** The entries of a directory, given as an absolute or "~"-relative guest path. */
    public java.util.List<Document> list(String path) throws IOException {
        return document(7, path, (output, input, socket) -> {
            status(input.readUnsignedByte(), "Cannot list " + path);
            var entries = new java.util.ArrayList<Document>();
            for (Document entry; (entry = readDocument(input, true)) != null; ) entries.add(entry);
            return entries;
        });
    }

    public Document stat(String path) throws IOException {
        return document(8, path, (output, input, socket) -> {
            status(input.readUnsignedByte(), "Cannot find " + path);
            return readDocument(input, false);
        });
    }

    /** A descriptor of a regular file opened by the guest user, in one of the open modes. */
    public ParcelFileDescriptor openDocument(String path, int mode) throws IOException {
        if (loopback != null) throw new IOException("Descriptor export requires Unix admission");
        if (mode < READ || mode > READ_WRITE_TRUNCATE) throw new IllegalArgumentException("Invalid open mode " + mode);
        return document(9, path, (output, input, socket) -> {
            output.writeByte(mode);
            return socket.receiveFile();
        });
    }

    /** Creates an empty file or a directory that does not exist yet. */
    public void create(String path, boolean directory) throws IOException {
        document(10, path, (output, input, socket) -> {
            output.writeByte(directory ? 1 : 0);
            status(input.readUnsignedByte(), "Cannot create " + path);
            return null;
        });
    }

    /** Removes a file, or a directory with its contents; links are removed, not followed. */
    public void delete(String path) throws IOException {
        document(11, path, (output, input, socket) -> {
            status(input.readUnsignedByte(), "Cannot delete " + path);
            return null;
        });
    }

    /** Renames or moves a document; an existing target is never replaced. */
    public void rename(String path, String target) throws IOException {
        byte[] encoded = documentPath(target);
        document(12, path, (output, input, socket) -> {
            output.writeInt(encoded.length); output.write(encoded);
            status(input.readUnsignedByte(), "Cannot rename " + path);
            return null;
        });
    }

    private <T> T document(int operation, String path, DocumentExchange<T> exchange) throws IOException {
        byte[] encoded = documentPath(path);
        return channel.exchange(socket -> {
            var output = new DataOutputStream(socket.getOutputStream());
            output.writeByte(operation); output.writeInt(encoded.length); output.write(encoded);
            return exchange.exchange(output, new java.io.DataInputStream(socket.getInputStream()), socket);
        });
    }

    private static byte[] documentPath(String path) throws IOException {
        byte[] encoded = path.getBytes(StandardCharsets.UTF_8);
        boolean home = path.equals("~") || path.startsWith("~/");
        if ((!home && !path.startsWith("/")) || path.indexOf('\0') >= 0 || encoded.length > 4096)
            throw new IOException("Invalid guest document path");
        return encoded;
    }

    private static void status(int errno, String message) throws GuestFileChannel.Rejected {
        if (errno != 0) throw new GuestFileChannel.Rejected(message + " (" + android.system.Os.strerror(errno) + ")", errno);
    }

    private static String readPath(java.io.DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length <= 0 || length > 4096) throw new IOException("Invalid guest path");
        byte[] value = new byte[length]; input.readFully(value);
        String path = new String(value, StandardCharsets.UTF_8);
        if (path.indexOf('\0') >= 0) throw new IOException("Invalid guest path");
        return path;
    }

    private static Document readDocument(java.io.DataInputStream input, boolean listing) throws IOException {
        int length = input.readInt();
        if (length == 0 && listing) return null;
        if (length <= 0 || length > 4096) throw new IOException("Invalid guest document");
        byte[] name = new byte[length]; input.readFully(name);
        char type = (char)input.readUnsignedByte();
        long size = input.readLong(), modified = input.readLong();
        boolean writable = input.readUnsignedByte() != 0;
        if (type != 'd' && type != 'f' && type != 'o') throw new IOException("Invalid guest document type");
        return new Document(new String(name, StandardCharsets.UTF_8), type, size, modified, writable);
    }

    @Override public void close() {
        channel.close();
        closeListeners();
    }

    private void closeListeners() {
        if (listener != null) listener.close();
        if (loopback != null) try { loopback.close(); } catch (IOException ignored) { }
    }
}
