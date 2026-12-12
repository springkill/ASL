#include "wayland_internal.h"
#include "magicdesk-desktop-outputs-v1-protocol.h"

#include <wlr/types/wlr_compositor.h>

#include <stdlib.h>
#include <string.h>

/* The outputs a nested whole-desktop compositor shows, one host toplevel each. */
struct MdwDesktopOutputs {
    MdwServer *server;
    struct wl_global *global;
    struct wl_list resources;
    MdwDesktopOutput *outputs;
    size_t count;
};

static void resource_destroy(struct wl_resource *resource) {
    wl_list_remove(wl_resource_get_link(resource));
}

static void handle_destroy(struct wl_client *client, struct wl_resource *resource) {
    (void)client;
    wl_resource_destroy(resource);
}

static void handle_assign(struct wl_client *client, struct wl_resource *resource,
        struct wl_resource *surface_resource, uint32_t output) {
    (void)client;
    struct MdwDesktopOutputs *outputs = wl_resource_get_user_data(resource);
    if (!outputs) return;
    struct wlr_surface *surface = wlr_surface_from_resource(surface_resource);
    if (!output || !mdw_toplevel_assign_output(outputs->server, surface, output)) {
        wl_resource_post_error(resource, 0, "assign needs an xdg_toplevel surface and a nonzero output");
    }
}

static bool contains(const MdwDesktopOutput *outputs, size_t count, uint32_t id);

static void handle_set_scale(struct wl_client *client, struct wl_resource *resource, uint32_t output, uint32_t scale) {
    (void)client;
    struct MdwDesktopOutputs *outputs = wl_resource_get_user_data(resource);
    if (!outputs || !scale || !contains(outputs->outputs, outputs->count, output)) return;
    MdwServer *server = outputs->server;
    if (server->events.desktop_output_scale) server->events.desktop_output_scale(server->events.context, output, scale);
}

static const struct magicdesk_desktop_outputs_v1_interface implementation = {
    .destroy = handle_destroy,
    .assign = handle_assign,
    .set_scale = handle_set_scale,
};

static void send_all(struct MdwDesktopOutputs *outputs, struct wl_resource *resource) {
    for (size_t i = 0; i < outputs->count; ++i) {
        const MdwDesktopOutput *output = &outputs->outputs[i];
        magicdesk_desktop_outputs_v1_send_output(resource, output->id, output->x, output->y, output->priority);
    }
}

static void bind(struct wl_client *client, void *data, uint32_t version, uint32_t id) {
    struct MdwDesktopOutputs *outputs = data;
    struct wl_resource *resource = wl_resource_create(client, &magicdesk_desktop_outputs_v1_interface,
            (int)version, id);
    if (!resource) { wl_client_post_no_memory(client); return; }
    wl_resource_set_implementation(resource, &implementation, outputs, resource_destroy);
    wl_list_insert(&outputs->resources, wl_resource_get_link(resource));
    send_all(outputs, resource);
    magicdesk_desktop_outputs_v1_send_done(resource);
}

static bool valid(const MdwDesktopOutput *outputs, size_t count) {
    if (count == 0 || count > 16) return false;
    for (size_t i = 0; i < count; ++i) {
        if (!outputs[i].id) return false;
        for (size_t j = 0; j < i; ++j) {
            if (outputs[j].id == outputs[i].id || outputs[j].priority == outputs[i].priority) return false;
        }
    }
    return true;
}

static bool contains(const MdwDesktopOutput *outputs, size_t count, uint32_t id) {
    for (size_t i = 0; i < count; ++i) if (outputs[i].id == id) return true;
    return false;
}

bool mdw_server_desktop_outputs(MdwServer *server, const MdwDesktopOutput *next, size_t count) {
    if (!server || !next || !valid(next, count)) return false;
    struct MdwDesktopOutputs *outputs = server->desktop_outputs;
    if (!outputs) {
        outputs = calloc(1, sizeof(*outputs));
        if (!outputs) return false;
        outputs->server = server;
        wl_list_init(&outputs->resources);
        outputs->global = wl_global_create(server->display, &magicdesk_desktop_outputs_v1_interface, 2, outputs, bind);
        if (!outputs->global) { free(outputs); return false; }
        server->desktop_outputs = outputs;
    }
    MdwDesktopOutput *copy = malloc(count * sizeof(*copy));
    if (!copy) return false;
    memcpy(copy, next, count * sizeof(*copy));
    struct wl_resource *resource;
    wl_resource_for_each(resource, &outputs->resources) {
        for (size_t i = 0; i < outputs->count; ++i) {
            if (!contains(copy, count, outputs->outputs[i].id)) {
                magicdesk_desktop_outputs_v1_send_removed(resource, outputs->outputs[i].id);
            }
        }
    }
    free(outputs->outputs);
    outputs->outputs = copy;
    outputs->count = count;
    wl_resource_for_each(resource, &outputs->resources) {
        send_all(outputs, resource);
        magicdesk_desktop_outputs_v1_send_done(resource);
    }
    return true;
}

void mdw_desktop_outputs_finish(MdwServer *server) {
    struct MdwDesktopOutputs *outputs = server->desktop_outputs;
    if (!outputs) return;
    struct wl_resource *resource, *next;
    wl_resource_for_each_safe(resource, next, &outputs->resources) {
        wl_resource_set_user_data(resource, NULL);
        wl_list_remove(wl_resource_get_link(resource));
        wl_list_init(wl_resource_get_link(resource));
    }
    wl_global_destroy(outputs->global);
    free(outputs->outputs);
    free(outputs);
    server->desktop_outputs = NULL;
}
