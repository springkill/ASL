package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** ASL's installed User and Shell environments supply the locations in Files. */
public final class LinuxDocumentsProvider extends LinuxHomeProvider {
    private final ExecutorService refresh = Executors.newSingleThreadExecutor(r -> new Thread(r, "LinuxDocumentRoots"));
    /** Root queries are frequent; a cached catalog is refreshed at most this often. */
    private static final long REFRESH_MILLIS = 10_000;
    private record Catalog(List<GuestEnvironmentCatalog.Entry> entries, List<Home> homes) { }
    private volatile Catalog environments;
    private final java.util.concurrent.atomic.AtomicLong refreshed = new java.util.concurrent.atomic.AtomicLong();

    static String key(GuestEnvironmentCatalog.Entry entry) {
        return entry.backend().wireName + ":" + entry.id();
    }

    private Catalog catalog(List<GuestEnvironmentCatalog.Entry> entries) {
        var context = getContext();
        return new Catalog(entries, entries.stream().map(environment ->
                new Home(key(environment), environment.name(),
                        context.getString(R.string.linux_documents_summary, context.getString(environment.backend().title())),
                        () -> backend(environment))).toList());
    }

    private Backend backend(GuestEnvironmentCatalog.Entry environment) {
        var execution = new CommandExecution(getContext(), environment.backend());
        return new Backend(execution.uid, execution.endpointFactory(), (socket, token, exited) -> {
            String script = "export MAGICDESK_GUEST_FILES_SOCKET=" + ShellCommandLine.quote(socket)
                    + " MAGICDESK_GUEST_FILES_TOKEN=" + ShellCommandLine.quote(token) + "\n" + command(environment.store());
            return execution.start(script, execution.home, "Linux documents", null, (status, output, failure) ->
                    exited.accept(failure != null ? ShellAccess.usefulMessage(failure) : output.strip()));
        });
    }

    /** The guest program that serves documents: the shared helper, mounted from the APK. */
    static String command(String store) {
        return "exec " + GuestLaunchPlan.TOOL + " exec " + ShellCommandLine.quote(store)
                + GuestGraphicalConnection.mountHelpers("\"${MAGICDESK_GUEST_LIBRARIES:?Missing helpers}\"")
                + " --env \"MAGICDESK_GUEST_FILES_SOCKET=$MAGICDESK_GUEST_FILES_SOCKET\""
                + " --env \"MAGICDESK_GUEST_FILES_TOKEN=$MAGICDESK_GUEST_FILES_TOKEN\""
                + " -- " + ShellCommandLine.quote(GuestGraphicalConnection.HELPERS + "/libmagicdesk_guest_files.so") + " --documents";
    }

    /** The catalogued environments; a cached list is returned at once and refreshed behind it. */
    @Override protected List<Home> homes(boolean cached) {
        var known = environments;
        long now = android.os.SystemClock.elapsedRealtime(), last = refreshed.get();
        if (cached && known != null) {
            if (now - last >= REFRESH_MILLIS && refreshed.compareAndSet(last, now)) refresh.execute(this::refreshRoots);
            return known.homes();
        }
        refreshed.set(now);
        var loaded = catalog(load());
        environments = loaded;
        return loaded.homes();
    }

    private void refreshRoots() {
        var previous = environments;
        var loaded = catalog(load());
        environments = loaded;
        if (previous == null || !loaded.entries().equals(previous.entries()))
            notifyRoots(getContext());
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
