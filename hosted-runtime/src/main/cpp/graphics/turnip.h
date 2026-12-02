#ifndef MAGICDESK_TURNIP_H
#define MAGICDESK_TURNIP_H
#include "graphics.h"

/* Process-wide bundled Turnip device used only to import Linux DMA-BUFs when the
 * Android Vulkan driver cannot. NULL when unavailable; *reason explains why. */
typedef struct MdgTurnip MdgTurnip;
typedef struct MdgTurnipCopy MdgTurnipCopy;
MdgTurnip *mdg_turnip_get(const char **reason);
/* Linear hardware buffer that receives the copy and is sampled by the Android device. */
AHardwareBuffer *mdg_turnip_target(MdgTurnip *turnip, unsigned width, unsigned height, MdgFormat format);
MdgTurnipCopy *mdg_turnip_copy_create(MdgTurnip *turnip, const MdgLinearDmaBuf *source,
        AHardwareBuffer *target, MdgImportError *error);
/* Consumes both wait FDs (-1 for none). On success *done_fd owns the copy's sync_file. */
bool mdg_turnip_copy_submit(MdgTurnipCopy *copy, int producer_fd, int consumer_fd, int *done_fd);
void mdg_turnip_copy_destroy(MdgTurnipCopy *copy);
#endif
