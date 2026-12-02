#include "wayland_server.h"
#include "dmabuf_test_filter.h"

MdwServer *__real_mdw_server_create_import(bool software, int import_driver);
MdwServer *__wrap_mdw_server_create_import(bool software, int import_driver) {
    /* Restrict only the test executor's compositor owner before GPU creation.
     * The APK process and unrelated Android services are not filtered. */
    dmabuf_test_deny_bridge(ENOTTY);
    return __real_mdw_server_create_import(software, import_driver);
}
