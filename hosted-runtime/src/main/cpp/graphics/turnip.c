/* Bundled Turnip DMA-BUF import bridge; see docs/graphics.md "Turnip import bridge".
 *
 * The Android Vulkan driver presents and samples. When it cannot import Linux
 * DMA-BUFs, a headless Turnip device copies each client buffer into an
 * AHardwareBuffer that MagicDesk allocated. The copy waits for the producer's
 * implicit write fences and the previous Android read, and exports a sync_file
 * that the Android device waits on before sampling. */
#define VK_NO_PROTOTYPES
#define VK_USE_PLATFORM_ANDROID_KHR
#include "turnip.h"
#include <android/hardware_buffer.h>
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/dma-buf.h>
#include <linux/dma-heap.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>
#include <vulkan/vulkan.h>

#define LOG(level, ...) __android_log_print(level, "MagicDeskGraphics", __VA_ARGS__)
/* Linear layout requested for bridge targets; the startup self-test proves it. */
#define TARGET_USAGE (AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_CPU_READ_RARELY)

/* Android Vulkan HAL ABI: hardware/hardware.h and hardware/hwvulkan.h. */
struct hw_module_t;
struct hw_device_t {
    uint32_t tag, version;
    struct hw_module_t *module;
    uint64_t reserved[12];
    int (*close)(struct hw_device_t *);
};
struct hw_module_methods_t { int (*open)(const struct hw_module_t *, const char *, struct hw_device_t **); };
struct hw_module_t {
    uint32_t tag;
    uint16_t module_api_version, hal_api_version;
    const char *id, *name, *author;
    struct hw_module_methods_t *methods;
    void *dso;
    uint64_t reserved[32 - 7];
};
typedef struct {
    struct hw_device_t common;
    PFN_vkEnumerateInstanceExtensionProperties EnumerateInstanceExtensionProperties;
    PFN_vkCreateInstance CreateInstance;
    PFN_vkGetInstanceProcAddr GetInstanceProcAddr;
} HalDevice;
typedef struct { int version, numFds, numInts; int data[]; } NativeHandle;

#define FUNCTIONS(X) \
    X(DestroyDevice) X(GetDeviceQueue) X(CreateBuffer) X(DestroyBuffer) X(GetBufferMemoryRequirements) \
    X(AllocateMemory) X(FreeMemory) X(BindBufferMemory) X(GetMemoryFdPropertiesKHR) \
    X(CreateCommandPool) X(DestroyCommandPool) X(AllocateCommandBuffers) X(ResetCommandBuffer) \
    X(BeginCommandBuffer) X(EndCommandBuffer) X(CmdPipelineBarrier) X(CmdCopyBuffer) \
    X(CreateFence) X(DestroyFence) X(ResetFences) X(WaitForFences) \
    X(CreateSemaphore) X(DestroySemaphore) X(ImportSemaphoreFdKHR) X(GetSemaphoreFdKHR) X(QueueSubmit)

struct MdgTurnip {
    void *library;
    HalDevice *hal;
    VkInstance instance;
    VkDevice device;
    VkQueue queue;
    pthread_mutex_t queue_lock;
    const NativeHandle *(*native_handle)(const AHardwareBuffer *);
    PFN_vkDestroyInstance DestroyInstance;
#define DECLARE(name) PFN_vk##name name;
    FUNCTIONS(DECLARE)
#undef DECLARE
};

struct MdgTurnipCopy {
    MdgTurnip *turnip;
    VkBuffer source, target;
    VkDeviceMemory source_memory, target_memory;
    VkCommandPool pool;
    VkCommandBuffer command;
    VkFence fence;
    VkSemaphore wait[2], done;
    bool pending;
};

static bool has_extension(const VkExtensionProperties *list, uint32_t count, const char *name) {
    for (uint32_t i = 0; i < count; ++i) if (!strcmp(list[i].extensionName, name)) return true;
    return false;
}

static const char *const extensions[] = {
    VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME, VK_EXT_EXTERNAL_MEMORY_DMA_BUF_EXTENSION_NAME,
    VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME, VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME,
};

static void turnip_destroy(MdgTurnip *turnip) {
    if (!turnip) return;
    if (turnip->device) turnip->DestroyDevice(turnip->device, NULL);
    if (turnip->instance && turnip->DestroyInstance) turnip->DestroyInstance(turnip->instance, NULL);
    if (turnip->hal && turnip->hal->common.close) turnip->hal->common.close(&turnip->hal->common);
    if (turnip->library) dlclose(turnip->library);
    pthread_mutex_destroy(&turnip->queue_lock);
    free(turnip);
}

/* The bundled driver sits beside this library, extracted or inside the APK. */
static void *load_library(void) {
    Dl_info self;
    if (!dladdr((void *)load_library, &self) || !self.dli_fname) return NULL;
    char path[4096];
    const char *slash = strrchr(self.dli_fname, '/');
    if (!slash || (size_t)(slash - self.dli_fname) + 32 >= sizeof(path)) return NULL;
    snprintf(path, sizeof(path), "%.*s/libmagicdesk_turnip.so", (int)(slash - self.dli_fname), self.dli_fname);
    return dlopen(path, RTLD_NOW | RTLD_LOCAL);
}

static const char *turnip_open(MdgTurnip *turnip) {
    /* Turnip drives KGSL only; never load it for other GPUs. */
    if (access("/dev/kgsl-3d0", R_OK | W_OK)) return "no accessible KGSL device";
    if (!(turnip->library = load_library())) return "bundled driver unavailable";
    struct hw_module_t *module = dlsym(turnip->library, "HMI");
    if (!module || !module->methods || !module->methods->open) return "driver HAL entry missing";
    if (module->methods->open(module, "vk0", (struct hw_device_t **)&turnip->hal) || !turnip->hal)
        return "driver HAL open failed";
    void *window = dlopen("libnativewindow.so", RTLD_NOW | RTLD_NOLOAD);
    if (!window) window = dlopen("libnativewindow.so", RTLD_NOW);
    turnip->native_handle = window ? (const NativeHandle *(*)(const AHardwareBuffer *))
        dlsym(window, "AHardwareBuffer_getNativeHandle") : NULL;
    if (!turnip->native_handle) return "hardware buffer handle access unavailable";
    PFN_vkGetInstanceProcAddr gipa = turnip->hal->GetInstanceProcAddr;
    VkApplicationInfo application = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
        .pApplicationName = "MagicDesk import bridge", .apiVersion = VK_API_VERSION_1_1};
    VkInstanceCreateInfo instance = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &application};
    if (turnip->hal->CreateInstance(&instance, NULL, &turnip->instance)) return "instance creation failed";
    turnip->DestroyInstance = (PFN_vkDestroyInstance)gipa(turnip->instance, "vkDestroyInstance");
    PFN_vkEnumeratePhysicalDevices enumerate = (PFN_vkEnumeratePhysicalDevices)gipa(turnip->instance, "vkEnumeratePhysicalDevices");
    PFN_vkEnumerateDeviceExtensionProperties device_extensions =
        (PFN_vkEnumerateDeviceExtensionProperties)gipa(turnip->instance, "vkEnumerateDeviceExtensionProperties");
    PFN_vkGetPhysicalDeviceQueueFamilyProperties queues =
        (PFN_vkGetPhysicalDeviceQueueFamilyProperties)gipa(turnip->instance, "vkGetPhysicalDeviceQueueFamilyProperties");
    PFN_vkCreateDevice create = (PFN_vkCreateDevice)gipa(turnip->instance, "vkCreateDevice");
    PFN_vkGetDeviceProcAddr gdpa = (PFN_vkGetDeviceProcAddr)gipa(turnip->instance, "vkGetDeviceProcAddr");
    if (!turnip->DestroyInstance || !enumerate || !device_extensions || !queues || !create || !gdpa) return "instance functions missing";
    uint32_t count = 1;
    VkPhysicalDevice physical = VK_NULL_HANDLE;
    VkResult result = enumerate(turnip->instance, &count, &physical);
    if ((result != VK_SUCCESS && result != VK_INCOMPLETE) || !count || !physical) return "no Adreno device";
    uint32_t available = 0;
    if (device_extensions(physical, NULL, &available, NULL)) return "extension query failed";
    VkExtensionProperties *list = calloc(available ? available : 1, sizeof(*list));
    if (!list) return "out of memory";
    bool supported = device_extensions(physical, NULL, &available, list) == VK_SUCCESS;
    for (unsigned i = 0; i < sizeof(extensions) / sizeof(*extensions); ++i)
        supported &= has_extension(list, available, extensions[i]);
    free(list);
    if (!supported) return "required external-memory extensions missing";
    VkQueueFamilyProperties family;
    uint32_t families = 1;
    queues(physical, &families, &family);
    if (!families || !(family.queueFlags & (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_TRANSFER_BIT))) return "no transfer queue";
    float priority = 1;
    VkDeviceQueueCreateInfo queue = {.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
        .queueFamilyIndex = 0, .queueCount = 1, .pQueuePriorities = &priority};
    VkDeviceCreateInfo info = {.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1,
        .pQueueCreateInfos = &queue, .enabledExtensionCount = sizeof(extensions) / sizeof(*extensions),
        .ppEnabledExtensionNames = extensions};
    if (create(physical, &info, NULL, &turnip->device)) return "device creation failed";
#define LOAD(name) if (!(turnip->name = (PFN_vk##name)gdpa(turnip->device, "vk" #name))) return "device function vk" #name " missing";
    FUNCTIONS(LOAD)
#undef LOAD
    turnip->GetDeviceQueue(turnip->device, 0, 0, &turnip->queue);
    return NULL;
}

/* Imports an FD prefix of `size` bytes as a transfer buffer. */
static bool import_buffer(MdgTurnip *turnip, int fd, VkDeviceSize size, VkBufferUsageFlags usage,
        VkBuffer *buffer, VkDeviceMemory *memory, MdgImportError *error) {
    off_t length = lseek(fd, 0, SEEK_END);
    error->available = length > 0 ? (uint64_t)length : 0;
    error->required = size;
    if (length <= 0 || (uint64_t)length < size) { error->operation = "bridge pixel extent"; return false; }
    VkMemoryFdPropertiesKHR properties = {.sType = VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR};
    VkResult result = turnip->GetMemoryFdPropertiesKHR(turnip->device, VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, fd, &properties);
    if (result) { error->operation = "bridge memory properties"; error->code = result; return false; }
    VkExternalMemoryBufferCreateInfo external = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_BUFFER_CREATE_INFO,
        .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT};
    VkBufferCreateInfo info = {.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .pNext = &external,
        .size = size, .usage = usage};
    if ((result = turnip->CreateBuffer(turnip->device, &info, NULL, buffer))) {
        error->operation = "bridge buffer"; error->code = result; return false;
    }
    VkMemoryRequirements requirements;
    turnip->GetBufferMemoryRequirements(turnip->device, *buffer, &requirements);
    uint32_t types = requirements.memoryTypeBits & properties.memoryTypeBits;
    error->required = requirements.size;
    /* Never pretend that padding outside the FD exists. */
    if (!types || requirements.size > (uint64_t)length) { error->operation = "bridge allocation size"; return false; }
    int owned = fcntl(fd, F_DUPFD_CLOEXEC, 0);
    if (owned < 0) { error->operation = "fcntl"; error->code = errno; return false; }
    VkImportMemoryFdInfoKHR import = {.sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR,
        .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, .fd = owned};
    VkMemoryAllocateInfo allocate = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .pNext = &import,
        .allocationSize = (uint64_t)length, .memoryTypeIndex = __builtin_ctz(types)};
    if ((result = turnip->AllocateMemory(turnip->device, &allocate, NULL, memory))) {
        close(owned); error->operation = "bridge import"; error->code = result; return false;
    }
    if ((result = turnip->BindBufferMemory(turnip->device, *buffer, *memory, 0))) {
        error->operation = "bridge bind"; error->code = result; return false;
    }
    return true;
}

static uint32_t bridge_format(MdgFormat format) {
    switch (format) {
    case MDG_RGBA: return AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
    case MDG_RGBX: return AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM;
    default: return 5; /* AHARDWAREBUFFER_FORMAT_B8G8R8A8_UNORM, outside the NDK enum. */
    }
}

AHardwareBuffer *mdg_turnip_target(MdgTurnip *turnip, unsigned width, unsigned height, MdgFormat format) {
    (void)turnip;
    AHardwareBuffer_Desc desc = {.width = width, .height = height, .layers = 1,
        .format = bridge_format(format), .usage = TARGET_USAGE};
    AHardwareBuffer *buffer = NULL;
    return AHardwareBuffer_allocate(&desc, &buffer) ? NULL : buffer;
}

void mdg_turnip_copy_destroy(MdgTurnipCopy *copy) {
    if (!copy) return;
    MdgTurnip *turnip = copy->turnip;
    // EVENT_WAIT: this copy's GPU fence; on timeout or loss the resources are leaked, never reused.
    if (copy->pending && copy->fence && turnip->WaitForFences(turnip->device, 1, &copy->fence, VK_TRUE, 5000000000ull)) {
        LOG(ANDROID_LOG_WARN, "Turnip bridge copy did not complete; retaining its resources");
        return;
    }
    if (copy->done) turnip->DestroySemaphore(turnip->device, copy->done, NULL);
    for (unsigned i = 0; i < 2; ++i) if (copy->wait[i]) turnip->DestroySemaphore(turnip->device, copy->wait[i], NULL);
    if (copy->fence) turnip->DestroyFence(turnip->device, copy->fence, NULL);
    if (copy->pool) turnip->DestroyCommandPool(turnip->device, copy->pool, NULL);
    if (copy->source) turnip->DestroyBuffer(turnip->device, copy->source, NULL);
    if (copy->target) turnip->DestroyBuffer(turnip->device, copy->target, NULL);
    if (copy->source_memory) turnip->FreeMemory(turnip->device, copy->source_memory, NULL);
    if (copy->target_memory) turnip->FreeMemory(turnip->device, copy->target_memory, NULL);
    free(copy);
}

MdgTurnipCopy *mdg_turnip_copy_create(MdgTurnip *turnip, const MdgLinearDmaBuf *source,
        AHardwareBuffer *target, MdgImportError *error) {
    MdgTurnipCopy *copy = calloc(1, sizeof(*copy));
    if (!copy) { error->operation = "bridge allocation"; return NULL; }
    copy->turnip = turnip;
    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(target, &desc);
    const NativeHandle *handle = turnip->native_handle(target);
    if (!handle || handle->numFds < 1) { error->operation = "bridge target handle"; goto fail; }
    uint64_t source_size = (uint64_t)source->offset + (uint64_t)(source->height - 1) * source->stride + (uint64_t)source->width * 4;
    uint64_t target_size = (uint64_t)desc.stride * 4 * desc.height;
    if (!import_buffer(turnip, source->fd, source_size, VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
            &copy->source, &copy->source_memory, error)) goto fail;
    if (!import_buffer(turnip, handle->data[0], target_size, VK_BUFFER_USAGE_TRANSFER_DST_BIT,
            &copy->target, &copy->target_memory, error)) goto fail;
    VkCommandPoolCreateInfo pool = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
        .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, .queueFamilyIndex = 0};
    VkCommandBufferAllocateInfo command = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
        .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1};
    VkFenceCreateInfo fence = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    VkSemaphoreCreateInfo plain = {.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
    VkExportSemaphoreCreateInfo exportable = {.sType = VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO,
        .handleTypes = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT};
    VkSemaphoreCreateInfo signalled = {.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO, .pNext = &exportable};
    if (turnip->CreateCommandPool(turnip->device, &pool, NULL, &copy->pool)) { error->operation = "bridge command pool"; goto fail; }
    command.commandPool = copy->pool;
    if (turnip->AllocateCommandBuffers(turnip->device, &command, &copy->command) ||
            turnip->CreateFence(turnip->device, &fence, NULL, &copy->fence) ||
            turnip->CreateSemaphore(turnip->device, &plain, NULL, &copy->wait[0]) ||
            turnip->CreateSemaphore(turnip->device, &plain, NULL, &copy->wait[1]) ||
            turnip->CreateSemaphore(turnip->device, &signalled, NULL, &copy->done)) {
        error->operation = "bridge synchronization"; goto fail;
    }
    /* Rows are fixed for this import; record once and resubmit. */
    VkBufferCopy *rows = calloc(source->height, sizeof(*rows));
    if (!rows) { error->operation = "bridge allocation"; goto fail; }
    for (unsigned y = 0; y < source->height; ++y)
        rows[y] = (VkBufferCopy){.srcOffset = source->offset + (VkDeviceSize)y * source->stride,
            .dstOffset = (VkDeviceSize)y * desc.stride * 4, .size = (VkDeviceSize)source->width * 4};
    VkCommandBufferBeginInfo begin = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    VkBufferMemoryBarrier acquire[2] = {
        {.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER, .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT, .dstQueueFamilyIndex = 0,
            .buffer = copy->source, .size = VK_WHOLE_SIZE},
        {.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER, .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT, .dstQueueFamilyIndex = 0,
            .buffer = copy->target, .size = VK_WHOLE_SIZE}};
    VkBufferMemoryBarrier release[2] = {
        {.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
            .srcQueueFamilyIndex = 0, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT,
            .buffer = copy->source, .size = VK_WHOLE_SIZE},
        {.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
            .srcQueueFamilyIndex = 0, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT,
            .buffer = copy->target, .size = VK_WHOLE_SIZE}};
    bool recorded = !turnip->BeginCommandBuffer(copy->command, &begin);
    if (recorded) {
        turnip->CmdPipelineBarrier(copy->command, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
            0, 0, NULL, 2, acquire, 0, NULL);
        turnip->CmdCopyBuffer(copy->command, copy->source, copy->target, source->height, rows);
        turnip->CmdPipelineBarrier(copy->command, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
            0, 0, NULL, 2, release, 0, NULL);
        recorded = !turnip->EndCommandBuffer(copy->command);
    }
    free(rows);
    if (!recorded) { error->operation = "bridge command recording"; goto fail; }
    return copy;
fail:
    mdg_turnip_copy_destroy(copy);
    return NULL;
}

static bool import_wait(MdgTurnip *turnip, VkSemaphore semaphore, int fd) {
    VkImportSemaphoreFdInfoKHR import = {.sType = VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR,
        .semaphore = semaphore, .flags = VK_SEMAPHORE_IMPORT_TEMPORARY_BIT,
        .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT, .fd = fd};
    if (turnip->ImportSemaphoreFdKHR(turnip->device, &import)) { close(fd); return false; }
    return true;
}

bool mdg_turnip_copy_submit(MdgTurnipCopy *copy, int producer_fd, int consumer_fd, int *done_fd) {
    MdgTurnip *turnip = copy->turnip;
    *done_fd = -1;
    // EVENT_WAIT: the previous copy's GPU fence. Consumers already waited on its
    // sync_file, so it is normally complete; a timeout rejects this frame.
    if (copy->pending && turnip->WaitForFences(turnip->device, 1, &copy->fence, VK_TRUE, 5000000000ull)) {
        if (producer_fd >= 0) close(producer_fd);
        if (consumer_fd >= 0) close(consumer_fd);
        return false;
    }
    copy->pending = false;
    VkSemaphore waits[2];
    VkPipelineStageFlags stages[2] = {VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT};
    uint32_t count = 0;
    bool imported = true;
    if (producer_fd >= 0) { imported &= import_wait(turnip, copy->wait[0], producer_fd); waits[count++] = copy->wait[0]; }
    if (consumer_fd >= 0) {
        if (imported) { imported &= import_wait(turnip, copy->wait[1], consumer_fd); waits[count++] = copy->wait[1]; }
        else close(consumer_fd);
    }
    if (!imported || turnip->ResetFences(turnip->device, 1, &copy->fence)) return false;
    VkSubmitInfo submit = {.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .waitSemaphoreCount = count,
        .pWaitSemaphores = waits, .pWaitDstStageMask = stages, .commandBufferCount = 1,
        .pCommandBuffers = &copy->command, .signalSemaphoreCount = 1, .pSignalSemaphores = &copy->done};
    pthread_mutex_lock(&turnip->queue_lock);
    VkResult result = turnip->QueueSubmit(turnip->queue, 1, &submit, copy->fence);
    pthread_mutex_unlock(&turnip->queue_lock);
    if (result) return false;
    copy->pending = true;
    VkSemaphoreGetFdInfoKHR exported = {.sType = VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR,
        .semaphore = copy->done, .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT};
    return turnip->GetSemaphoreFdKHR(turnip->device, &exported, done_fd) == VK_SUCCESS;
}

/* Proves this device's buffer convention: a linear copy into the hardware
 * buffer's first FD reads back unchanged through gralloc's CPU mapping. */
static const char *self_test(MdgTurnip *turnip, MdgFormat format) {
    enum { WIDTH = 67, HEIGHT = 9, STRIDE = 80 * 4 };
    int heap = open("/dev/dma_heap/system", O_RDONLY | O_CLOEXEC);
    if (heap < 0) return "dma-heap unavailable";
    struct dma_heap_allocation_data allocation = {.len = STRIDE * HEIGHT, .fd_flags = O_RDWR | O_CLOEXEC};
    int failed = ioctl(heap, DMA_HEAP_IOCTL_ALLOC, &allocation);
    close(heap);
    if (failed) return "dma-heap allocation failed";
    int fd = (int)allocation.fd;
    uint32_t *pixels = mmap(NULL, allocation.len, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (pixels == MAP_FAILED) { close(fd); return "dma-heap mapping failed"; }
    struct dma_buf_sync sync = {.flags = DMA_BUF_SYNC_START | DMA_BUF_SYNC_WRITE};
    ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync);
    for (unsigned y = 0; y < HEIGHT; ++y)
        for (unsigned x = 0; x < WIDTH; ++x) pixels[y * (STRIDE / 4) + x] = 0xff000000u | (x << 16) | (y << 8) | (x ^ y);
    sync.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE;
    ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync);
    munmap(pixels, allocation.len);
    const char *reason = NULL;
    AHardwareBuffer *target = mdg_turnip_target(turnip, WIDTH, HEIGHT, format);
    MdgLinearDmaBuf source = {.fd = fd, .width = WIDTH, .height = HEIGHT, .stride = STRIDE, .format = format};
    MdgImportError error = {0};
    MdgTurnipCopy *copy = target ? mdg_turnip_copy_create(turnip, &source, target, &error) : NULL;
    int done = -1;
    if (!target) reason = "hardware buffer allocation failed";
    else if (!copy) reason = error.operation;
    else if (!mdg_turnip_copy_submit(copy, -1, -1, &done)) reason = "copy submission failed";
    void *mapped = NULL;
    /* AHardwareBuffer_lock consumes the fence. */
    if (!reason && AHardwareBuffer_lock(target, AHARDWAREBUFFER_USAGE_CPU_READ_RARELY, done, NULL, &mapped)) {
        reason = "hardware buffer CPU mapping failed";
    } else if (!reason) {
        AHardwareBuffer_Desc desc;
        AHardwareBuffer_describe(target, &desc);
        for (unsigned y = 0; y < HEIGHT && !reason; ++y)
            for (unsigned x = 0; x < WIDTH; ++x)
                if (((uint32_t *)mapped)[y * desc.stride + x] != (0xff000000u | (x << 16) | (y << 8) | (x ^ y))) {
                    reason = "hardware buffer layout differs from a linear copy"; break;
                }
        AHardwareBuffer_unlock(target, NULL);
    } else if (done >= 0) close(done);
    mdg_turnip_copy_destroy(copy);
    if (target) AHardwareBuffer_release(target);
    close(fd);
    return reason;
}

static pthread_once_t once = PTHREAD_ONCE_INIT;
static MdgTurnip *shared;
static const char *unavailable;

static void initialize(void) {
    MdgTurnip *turnip = calloc(1, sizeof(*turnip));
    if (!turnip) { unavailable = "out of memory"; return; }
    pthread_mutex_init(&turnip->queue_lock, NULL);
    const char *reason = turnip_open(turnip);
    if (!reason) reason = self_test(turnip, MDG_BGRA);
    if (!reason) reason = self_test(turnip, MDG_RGBA);
    if (reason) {
        unavailable = reason;
        LOG(ANDROID_LOG_INFO, "Turnip import bridge unavailable: %s", reason);
        turnip_destroy(turnip);
        return;
    }
    LOG(ANDROID_LOG_INFO, "Turnip import bridge ready");
    shared = turnip;
}

MdgTurnip *mdg_turnip_get(const char **reason) {
    pthread_once(&once, initialize);
    if (reason) *reason = shared ? NULL : unavailable;
    return shared;
}
