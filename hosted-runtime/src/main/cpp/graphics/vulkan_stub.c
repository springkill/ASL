#include "graphics_internal.h"
MdgSubmitResult mdg_dmabuf_ready(MdgImage *image, int *fd) { (void)image; *fd = -1; return MDG_SUBMIT_FAILED; }
bool mdg_vk_ready(const MdgDevice *device) { (void)device; return false; }
bool mdg_vk_create(MdgDevice *d) { (void)d; return false; }
void mdg_vk_destroy(MdgDevice *d) { (void)d; }
bool mdg_vk_image(MdgImage *i) { (void)i; return false; }
bool mdg_vk_linear_dmabuf(const MdgDevice *d) { (void)d; return false; }
bool mdg_vk_import_dmabuf(MdgImage *i, const MdgLinearDmaBuf *b, MdgImportError *e) { (void)i; (void)b; (void)e; return false; }
bool mdg_dmabuf_acquire(MdgImage *i, int *fd) { (void)i; *fd = -1; return false; }
MdgSubmitResult mdg_vk_prepare(MdgPass *p, int *fd) { (void)p; *fd = -1; return MDG_SUBMIT_OK; }
void mdg_vk_image_destroy(MdgImage *i) { (void)i; }
bool mdg_vk_submit(MdgPass *p) { (void)p; return false; }
bool mdg_vk_complete(MdgPass *p) { (void)p; return true; }
void mdg_vk_pass_destroy(MdgPass *p) { (void)p; }
#include "turnip.h"
MdgTurnip *mdg_turnip_get(const char **reason) { if (reason) *reason = "not an Android build"; return NULL; }
AHardwareBuffer *mdg_turnip_target(MdgTurnip *t, unsigned w, unsigned h, MdgFormat f) { (void)t; (void)w; (void)h; (void)f; return NULL; }
MdgTurnipCopy *mdg_turnip_copy_create(MdgTurnip *t, const MdgLinearDmaBuf *s, AHardwareBuffer *b, MdgImportError *e) {
    (void)t; (void)s; (void)b; (void)e; return NULL;
}
bool mdg_turnip_copy_submit(MdgTurnipCopy *c, int p, int r, int *d) { (void)c; (void)p; (void)r; *d = -1; return false; }
void mdg_turnip_copy_destroy(MdgTurnipCopy *c) { (void)c; }
