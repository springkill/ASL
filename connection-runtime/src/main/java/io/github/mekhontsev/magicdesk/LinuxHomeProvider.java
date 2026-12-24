package io.github.mekhontsev.magicdesk;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.system.OsConstants;
import android.webkit.MimeTypeMap;
import io.github.mekhontsev.magicdesk.hosted.GuestFileBridge;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One Files location per Linux home. Android owns picker grants. Both kinds of
 * APK open files with the same guest helper and return its descriptors directly. */
public abstract class LinuxHomeProvider extends DocumentsProvider {
    public static final String SUFFIX = ".linux-documents";
    public interface Launcher {
        java.io.Closeable start(String socket, String token, Consumer<String> exited) throws IOException;
    }
    public record Backend(int uid, ExecutorSocketEndpoint.Factory endpoints, Launcher launcher) { }
    /** {@code key} names the location in saved document URIs. {@code scope} is the executor and
     * store that folder mounts and exclusive store operations also use; it owns the file helper. */
    public record Home(String key, String scope, String name, String summary, Supplier<Backend> backend) { }
    protected abstract List<Home> homes(boolean cached);

    private String authority() { return getContext().getPackageName() + SUFFIX; }

    public static void notifyRoots(android.content.Context context) {
        context.getContentResolver().notifyChange(DocumentsContract.buildRootsUri(context.getPackageName() + SUFFIX), null);
    }

    /** Whether a document of this app belongs to the environment with this executor and store. */
    public static boolean owns(android.content.Context context, String scope, String documentId) throws IOException {
        try (var client = context.getContentResolver().acquireContentProviderClient(context.getPackageName() + SUFFIX)) {
            if (client == null || !(client.getLocalContentProvider() instanceof LinuxHomeProvider provider))
                throw new IOException("Linux files are not available");
            return provider.owns(scope, documentId);
        }
    }

    final boolean owns(String scope, String documentId) throws FileNotFoundException {
        return environment(Id.parse(documentId)).scope().equals(scope);
    }

    private static final String HOME = "~";
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_ICON,
            Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_DOCUMENT_ID};
    private static final String[] DOCUMENT_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};
    /** A document: an environment and an absolute or home-relative guest path. */
    record Id(String environment, String path) {
        static Id parse(String documentId) throws FileNotFoundException {
            int backend = documentId.indexOf(':'), environment = backend < 0 ? -1 : documentId.indexOf(':', backend + 1);
            if (backend <= 0 || environment <= backend + 1) throw new FileNotFoundException("Unknown document " + documentId);
            String path = documentId.substring(environment + 1);
            if (!path.equals(HOME) && !path.startsWith(HOME + "/") && !path.startsWith("/"))
                throw new FileNotFoundException("Unknown document " + documentId);
            if (!path.equals(HOME) && !path.equals("/")) {
                for (String segment : path.substring(path.indexOf('/') + 1).split("/", -1)) requireName(segment);
            }
            return new Id(documentId.substring(0, environment), path);
        }
        Id child(String name) throws FileNotFoundException {
            requireName(name);
            return new Id(environment, path.endsWith("/") ? path + name : path + "/" + name);
        }
        Id parent() {
            int slash = path.lastIndexOf('/');
            return new Id(environment, slash <= 0 ? (path.startsWith("/") ? "/" : HOME) : path.substring(0, slash));
        }
        String name() { return path.substring(path.lastIndexOf('/') + 1); }
        boolean contains(Id other) {
            return environment.equals(other.environment) && (other.path.equals(path)
                    || other.path.startsWith(path.endsWith("/") ? path : path + "/"));
        }
        @Override public String toString() { return environment + ":" + path; }
    }

    @Override public boolean onCreate() { return true; }

    @Override public Cursor queryRoots(String[] projection) throws FileNotFoundException {
        var result = new MatrixCursor(projection != null ? projection : ROOT_COLUMNS);
        var context = getContext();
        for (var environment : homes(true)) {
            String key = environment.key();
            result.newRow()
                    .add(Root.COLUMN_ROOT_ID, key)
                    .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD | Root.FLAG_LOCAL_ONLY)
                    .add(Root.COLUMN_ICON, context.getApplicationInfo().icon)
                    .add(Root.COLUMN_TITLE, environment.name())
                    .add(Root.COLUMN_SUMMARY, environment.summary())
                    .add(Root.COLUMN_DOCUMENT_ID, key + ":" + HOME);
        }
        result.setNotificationUri(context.getContentResolver(), DocumentsContract.buildRootsUri(authority()));
        return result;
    }

    @Override public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        var id = Id.parse(documentId);
        var document = call(id, files -> files.stat(id.path));
        boolean parentWritable = id.path.equals(HOME) || id.path.equals("/") ? false
                : call(id.parent(), files -> files.stat(id.parent().path)).writable();
        var result = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        add(result, id, id.path.equals(HOME) ? environment(id).name() : document.name(), document, parentWritable);
        return result;
    }

    @Override public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        var parent = Id.parse(parentDocumentId);
        var listing = call(parent, files -> new Listing(files.stat(parent.path), files.list(parent.path)));
        var result = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        for (var document : listing.entries()) {
            add(result, parent.child(document.name()), document.name(), document, listing.directory().writable());
        }
        result.setNotificationUri(getContext().getContentResolver(),
                DocumentsContract.buildChildDocumentsUri(authority(), parentDocumentId));
        return result;
    }

    private record Listing(GuestFileBridge.Document directory, List<GuestFileBridge.Document> entries) { }

    @Override public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        var id = Id.parse(documentId);
        int open = openMode(mode);
        var descriptor = call(id, files -> files.openDocument(id.path, open));
        if (open != GuestFileBridge.READ) changed(id.parent());
        return descriptor;
    }

    static int openMode(String mode) throws FileNotFoundException {
        return switch (mode == null ? "r" : mode) {
            case "r" -> GuestFileBridge.READ;
            case "w", "wt" -> GuestFileBridge.WRITE_TRUNCATE;
            case "wa" -> GuestFileBridge.WRITE_APPEND;
            case "rw" -> GuestFileBridge.READ_WRITE;
            case "rwt" -> GuestFileBridge.READ_WRITE_TRUNCATE;
            default -> throw new FileNotFoundException("Unsupported open mode " + mode);
        };
    }

    @Override public String createDocument(String parentDocumentId, String mimeType, String displayName)
            throws FileNotFoundException {
        var parent = Id.parse(parentDocumentId);
        boolean directory = Document.MIME_TYPE_DIR.equals(mimeType);
        String name = displayName(displayName, mimeType, directory);
        var created = call(parent, files -> {
            for (int attempt = 1; ; attempt++) {
                var candidate = parent.child(attempt == 1 ? name : numbered(name, attempt, directory));
                try {
                    files.create(candidate.path, directory);
                    return candidate;
                } catch (GuestFileBridge.GuestFileException exists) {
                    if (exists.errno() != OsConstants.EEXIST || attempt == 100) throw exists;
                }
            }
        });
        changed(parent);
        return created.toString();
    }

    @Override public void deleteDocument(String documentId) throws FileNotFoundException {
        var id = Id.parse(documentId);
        requireMovable(id);
        call(id, files -> { files.delete(id.path); return null; });
        changed(id.parent());
    }

    @Override public void removeDocument(String documentId, String parentDocumentId) throws FileNotFoundException {
        deleteDocument(documentId);
    }

    @Override public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        var id = Id.parse(documentId);
        requireMovable(id);
        var renamed = id.parent().child(displayName);
        call(id, files -> { files.rename(id.path, renamed.path); return null; });
        changed(id.parent());
        return renamed.toString();
    }

    @Override public String moveDocument(String sourceDocumentId, String sourceParentDocumentId,
            String targetParentDocumentId) throws FileNotFoundException {
        var source = Id.parse(sourceDocumentId);
        var target = Id.parse(targetParentDocumentId).child(source.name());
        requireMovable(source);
        if (!source.environment.equals(target.environment) || source.contains(target))
            throw new FileNotFoundException("Cannot move " + source.name() + " there");
        call(source, files -> { files.rename(source.path, target.path); return null; });
        changed(source.parent());
        changed(target.parent());
        return target.toString();
    }

    @Override public boolean isChildDocument(String parentDocumentId, String documentId) {
        try { return Id.parse(parentDocumentId).contains(Id.parse(documentId)); }
        catch (FileNotFoundException unknown) { return false; }
    }

    @Override public String getDocumentType(String documentId) throws FileNotFoundException {
        var id = Id.parse(documentId);
        return mimeType(id.name(), call(id, files -> files.stat(id.path)));
    }

    private void add(MatrixCursor cursor, Id id, String name, GuestFileBridge.Document document, boolean parentWritable) {
        int flags = 0;
        if (document.directory() && document.writable()) flags |= Document.FLAG_DIR_SUPPORTS_CREATE;
        if (document.regular() && document.writable()) flags |= Document.FLAG_SUPPORTS_WRITE;
        if (parentWritable) flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME
                | Document.FLAG_SUPPORTS_MOVE | Document.FLAG_SUPPORTS_REMOVE;
        cursor.newRow()
                .add(Document.COLUMN_DOCUMENT_ID, id.toString())
                .add(Document.COLUMN_DISPLAY_NAME, name)
                .add(Document.COLUMN_MIME_TYPE, mimeType(name, document))
                .add(Document.COLUMN_SIZE, document.regular() ? document.size() : null)
                .add(Document.COLUMN_LAST_MODIFIED, document.modified())
                .add(Document.COLUMN_FLAGS, flags);
    }

    static String mimeType(String name, GuestFileBridge.Document document) {
        if (document.directory()) return Document.MIME_TYPE_DIR;
        int dot = name.lastIndexOf('.');
        String type = dot <= 0 ? null : MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        return type != null ? type : "application/octet-stream";
    }

    /** The name to create: Android's display name, with an extension for its type when it lacks one. */
    static String displayName(String displayName, String mimeType, boolean directory) throws FileNotFoundException {
        String name = displayName == null ? "" : displayName.strip();
        requireName(name);
        if (directory || name.contains(".")) return name;
        String extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType);
        return extension == null ? name : name + "." + extension;
    }

    static String numbered(String name, int attempt, boolean directory) {
        int dot = directory ? -1 : name.lastIndexOf('.');
        return dot <= 0 ? name + " (" + attempt + ")" : name.substring(0, dot) + " (" + attempt + ")" + name.substring(dot);
    }

    private static void requireName(String name) throws FileNotFoundException {
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('/') >= 0 || name.indexOf('\0') >= 0)
            throw new FileNotFoundException("Invalid name " + name);
    }

    private static void requireMovable(Id id) throws FileNotFoundException {
        if (id.path.equals(HOME) || id.path.equals("/")) throw new FileNotFoundException("The home directory stays in place");
    }

    private void changed(Id directory) {
        getContext().getContentResolver().notifyChange(
                DocumentsContract.buildChildDocumentsUri(authority(), directory.toString()), null);
    }

    private <T> T call(Id id, LinuxDocumentServers.Operation<T> operation) throws FileNotFoundException {
        var environment = environment(id);
        try {
            return LinuxDocumentServers.call(environment, operation);
        } catch (IOException | RuntimeException failure) {
            var missing = new FileNotFoundException(failure.getMessage());
            missing.initCause(failure);
            throw missing;
        }
    }

    private Home environment(Id id) throws FileNotFoundException {
        for (boolean cached : new boolean[] {true, false}) {
            for (var environment : homes(cached)) {
                if (environment.key().equals(id.environment)) return environment;
            }
        }
        throw new FileNotFoundException("The Linux environment of this document is not available");
    }
}
