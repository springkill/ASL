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
import io.github.mekhontsev.magicdesk.documents.GuestFileChannel;
import io.github.mekhontsev.magicdesk.hosted.GuestFileBridge;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Linux files in Android's file picker and Files app: one root per Linux environment of the
 * User and Shell executors, starting at the environment user's home directory.
 *
 * <p>Every operation runs inside the environment as its user, through {@link LinuxDocumentServers}.
 * Opening a document returns the guest's own file descriptor, so reads and writes reach the
 * environment directly, without a copy. Hidden (dot) entries are listed; file managers hide
 * them unless asked to show them.
 */
public final class LinuxDocumentsProvider extends DocumentsProvider {
    static final String AUTHORITY = BuildConfig.APPLICATION_ID + ".linux-documents";
    private static final String HOME = "~";
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_ICON,
            Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_DOCUMENT_ID};
    private static final String[] DOCUMENT_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};
    private final ExecutorService refresh = Executors.newSingleThreadExecutor(r -> new Thread(r, "LinuxDocumentRoots"));
    /** Root queries are frequent; a cached catalog is refreshed at most this often. */
    private static final long REFRESH_MILLIS = 10_000;
    private volatile List<GuestEnvironmentCatalog.Entry> environments;
    private final java.util.concurrent.atomic.AtomicLong refreshed = new java.util.concurrent.atomic.AtomicLong();

    /** A document: an environment and an absolute or home-relative guest path. */
    record Id(String environment, String path) {
        static Id parse(String documentId) throws FileNotFoundException {
            int backend = documentId.indexOf(':'), environment = backend < 0 ? -1 : documentId.indexOf(':', backend + 1);
            if (environment < 0) throw new FileNotFoundException("Unknown document " + documentId);
            String path = documentId.substring(environment + 1);
            if (!path.equals(HOME) && !path.startsWith(HOME + "/") && !path.startsWith("/"))
                throw new FileNotFoundException("Unknown document " + documentId);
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
        for (var environment : environments(true)) {
            String key = LinuxDocumentServers.key(environment);
            result.newRow()
                    .add(Root.COLUMN_ROOT_ID, key)
                    .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD | Root.FLAG_LOCAL_ONLY)
                    .add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
                    .add(Root.COLUMN_TITLE, environment.name())
                    .add(Root.COLUMN_SUMMARY, context.getString(R.string.linux_documents_summary,
                            context.getString(environment.backend().title())))
                    .add(Root.COLUMN_DOCUMENT_ID, key + ":" + HOME);
        }
        result.setNotificationUri(context.getContentResolver(), DocumentsContract.buildRootsUri(AUTHORITY));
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
                DocumentsContract.buildChildDocumentsUri(AUTHORITY, parentDocumentId));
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
                } catch (GuestFileChannel.Rejected exists) {
                    if (exists.errno != OsConstants.EEXIST || attempt == 100) throw exists;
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
                DocumentsContract.buildChildDocumentsUri(AUTHORITY, directory.toString()), null);
    }

    private <T> T call(Id id, LinuxDocumentServers.Operation<T> operation) throws FileNotFoundException {
        var environment = environment(id);
        try {
            return LinuxDocumentServers.call(getContext(), environment, operation);
        } catch (IOException | RuntimeException failure) {
            var missing = new FileNotFoundException(ShellAccess.usefulMessage(failure));
            missing.initCause(failure);
            throw missing;
        }
    }

    private GuestEnvironmentCatalog.Entry environment(Id id) throws FileNotFoundException {
        for (boolean cached : new boolean[] {true, false}) {
            for (var environment : environments(cached)) {
                if (LinuxDocumentServers.key(environment).equals(id.environment)) return environment;
            }
        }
        throw new FileNotFoundException("The Linux environment of this document is not available");
    }

    /** The catalogued environments; a cached list is returned at once and refreshed behind it. */
    private List<GuestEnvironmentCatalog.Entry> environments(boolean cached) {
        var known = environments;
        long now = android.os.SystemClock.elapsedRealtime(), last = refreshed.get();
        if (cached && known != null) {
            if (now - last >= REFRESH_MILLIS && refreshed.compareAndSet(last, now)) refresh.execute(this::refreshRoots);
            return known;
        }
        refreshed.set(now);
        var loaded = load();
        environments = loaded;
        return loaded;
    }

    private void refreshRoots() {
        var previous = environments;
        var loaded = load();
        environments = loaded;
        if (!loaded.equals(previous))
            getContext().getContentResolver().notifyChange(DocumentsContract.buildRootsUri(AUTHORITY), null);
    }

    private List<GuestEnvironmentCatalog.Entry> load() {
        var backends = new ArrayList<>(List.of(DesktopExecBackend.APP));
        if (ShellAccess.isReady()) backends.add(DesktopExecBackend.SHELL);
        var result = new ArrayList<GuestEnvironmentCatalog.Entry>();
        for (var backend : backends) {
            var entries = new CompletableFuture<List<GuestEnvironmentCatalog.Entry>>();
            try (var request = GuestEnvironmentCatalog.load(new CommandExecution(getContext(), backend), (items, error) -> {
                if (error != null) entries.completeExceptionally(error); else entries.complete(items);
            })) {
                // EVENT_WAIT: catalog command completion; expiry omits this executor's roots.
                result.addAll(entries.get(20, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception unavailable) {
                android.util.Log.w("MagicDeskLinuxDocuments", "No " + backend.wireName + " environments", unavailable);
            }
        }
        return List.copyOf(result);
    }
}
