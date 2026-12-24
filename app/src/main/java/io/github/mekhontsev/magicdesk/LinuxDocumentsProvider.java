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

    private Home home(CommandExecution execution, GuestEnvironmentCatalog.Entry environment) {
        var context = getContext();
        return new Home(environment.backend().wireName + ":" + environment.id(),
                GuestLaunchSettings.scope(execution, environment.store()), environment.name(),
                context.getString(R.string.linux_documents_summary, context.getString(environment.backend().title())),
                () -> backend(environment));
    }

    private Backend backend(GuestEnvironmentCatalog.Entry environment) {
        var execution = new CommandExecution(getContext(), environment.backend());
        return new Backend(execution.uid, execution.endpointFactory(), (socket, token, exited) -> {
            String script = "export MAGICDESK_GUEST_FILES_SOCKET=" + ShellCommandLine.quote(socket)
                    + " MAGICDESK_GUEST_FILES_TOKEN=" + ShellCommandLine.quote(token) + "\n" + command(environment.store());
            return execution.startTracked(script, execution.home, null, null, (result, failure) ->
                    exited.accept(failure != null ? ShellAccess.usefulMessage(failure) : result.output().strip()));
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
        var loaded = load();
        environments = loaded;
        return loaded.homes();
    }

    private void refreshRoots() {
        var previous = environments;
        var loaded = load();
        environments = loaded;
        if (previous == null || !loaded.entries().equals(previous.entries()))
            notifyRoots(getContext());
    }

    private Catalog load() {
        var backends = new ArrayList<>(List.of(DesktopExecBackend.APP));
        if (ShellAccess.isReady()) backends.add(DesktopExecBackend.SHELL);
        var result = new ArrayList<GuestEnvironmentCatalog.Entry>();
        var homes = new ArrayList<Home>();
        for (var backend : backends) {
            var entries = new CompletableFuture<List<GuestEnvironmentCatalog.Entry>>();
            try {
                var execution = new CommandExecution(getContext(), backend);
                try (var request = GuestEnvironmentCatalog.load(execution, (items, error) -> {
                    if (error != null) entries.completeExceptionally(error); else entries.complete(items);
                })) {
                    // EVENT_WAIT: catalog command completion; expiry omits this executor's roots.
                    for (var entry : entries.get(20, TimeUnit.SECONDS)) {
                        result.add(entry);
                        homes.add(home(execution, entry));
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception unavailable) {
                android.util.Log.w("MagicDeskLinuxDocuments", "No " + backend.wireName + " environments", unavailable);
            }
        }
        return new Catalog(List.copyOf(result), List.copyOf(homes));
    }
}
