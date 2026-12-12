#define WLR_USE_UNSTABLE
#include "client_disconnect.h"
#include "magicdesk-desktop-outputs-v1-client-protocol.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>
#include <wayland-client.h>

/* A nested desktop compositor's side of magicdesk_desktop_outputs_v1. */
struct Client {
    struct magicdesk_desktop_outputs_v1 *outputs;
    uint32_t version, announced;
    bool done;
};
static void output(void *data, struct magicdesk_desktop_outputs_v1 *outputs, uint32_t id,
        int32_t x, int32_t y, uint32_t priority) {
    (void)outputs; (void)x; (void)y; (void)priority;
    struct Client *c = data;
    assert(id == 1 || id == 2);
    c->announced |= 1u << id;
}
static void removed(void *data, struct magicdesk_desktop_outputs_v1 *outputs, uint32_t id) {
    (void)data; (void)outputs; (void)id;
    abort();
}
static void done(void *data, struct magicdesk_desktop_outputs_v1 *outputs) {
    (void)outputs;
    ((struct Client *)data)->done = true;
}
static const struct magicdesk_desktop_outputs_v1_listener listener = {
    .output = output, .removed = removed, .done = done,
};
static void global(void *data, struct wl_registry *registry, uint32_t id, const char *interface, uint32_t version) {
    struct Client *c = data;
    if (strcmp(interface, magicdesk_desktop_outputs_v1_interface.name)) return;
    c->version = version;
    c->outputs = wl_registry_bind(registry, id, &magicdesk_desktop_outputs_v1_interface, 2);
    magicdesk_desktop_outputs_v1_add_listener(c->outputs, &listener, c);
}
static void global_remove(void *data, struct wl_registry *registry, uint32_t name) {
    (void)data; (void)registry; (void)name;
}
static const struct wl_registry_listener registry_listener = {.global = global, .global_remove = global_remove};
static void client(const char *socket) {
    struct wl_display *display = wl_display_connect(socket);
    assert(display);
    struct Client c = {0};
    wl_registry_add_listener(wl_display_get_registry(display), &registry_listener, &c);
    // EVENT_WAIT: the bind delivers the announced outputs; CTest's deadline fails a missing done.
    while (!c.done) assert(wl_display_dispatch(display) >= 0);
    assert(c.version == 2 && c.announced == ((1u << 1) | (1u << 2)));
    // The host ignores an unknown output and a zero scale, and keeps the others in order.
    magicdesk_desktop_outputs_v1_set_scale(c.outputs, 9, 150);
    magicdesk_desktop_outputs_v1_set_scale(c.outputs, 2, 0);
    magicdesk_desktop_outputs_v1_set_scale(c.outputs, 2, 210);
    magicdesk_desktop_outputs_v1_set_scale(c.outputs, 1, 240);
    assert(wl_display_roundtrip(display) >= 0);
    magicdesk_desktop_outputs_v1_destroy(c.outputs);
    wl_display_disconnect(display);
}

struct Host { unsigned count; uint32_t output[4], scale[4]; };
static void scale(void *data, uint32_t output, uint32_t value) {
    struct Host *h = data;
    assert(h->count < 4);
    h->output[h->count] = output;
    h->scale[h->count++] = value;
}
int main(void) {
    char path[4096];
    snprintf(path, sizeof(path), "%s/mdw-desktop-outputs-XXXXXX", getenv("TMPDIR") ? getenv("TMPDIR") : "/tmp");
    assert(mkdtemp(path) && setenv("XDG_RUNTIME_DIR", path, 1) == 0);
    MdwServer *server = mdw_server_create(false);
    assert(server);
    struct Host h = {0};
    MdwEvents events = {.context = &h, .desktop_output_scale = scale};
    mdw_server_set_events(server, &events);
    const MdwDesktopOutput outputs[] = {{.id = 1, .x = 0, .y = 0, .priority = 0}, {.id = 2, .x = 1293, .y = 0, .priority = 1}};
    assert(mdw_server_desktop_outputs(server, outputs, 2));
    pid_t pid = fork();
    assert(pid >= 0);
    if (!pid) { client(mdw_server_socket(server)); _exit(0); }
    dispatch_until_clients_disconnect(server);
    int status;
    assert(waitpid(pid, &status, 0) == pid && WIFEXITED(status) && WEXITSTATUS(status) == 0);
    assert(h.count == 2);
    assert(h.output[0] == 2 && h.scale[0] == 210);
    assert(h.output[1] == 1 && h.scale[1] == 240);
    mdw_server_destroy(server);
    assert(rmdir(path) == 0);
    puts("desktop output scales chosen by the nested compositor reach the host");
    return 0;
}
