#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include <errno.h>
#include <dirent.h>
#include <fcntl.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/file.h>
#include <sys/time.h>
#include <sys/un.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <unistd.h>
#include <limits.h>
#include <pwd.h>
#include <sys/syscall.h>
#include "magicdesk_guest_session.inc"
#include "magicdesk_child_fds.h"
#include "magicdesk_parent_socket.h"
#include "magicdesk_unix_connect.h"

static int exec_session(const char *protocol, int count, char **command) {
    char **args = calloc((size_t)count + 6, sizeof(*args));
    if (!args) return -1;
    args[0] = "sh";
    // Load the guest profile before D-Bus so activated services inherit its graphics policy.
    args[1] = "-lc";
    args[2] = (char *)md_guest_session;
    args[3] = "magicdesk-session";
    args[4] = (char *)protocol;
    for (int i = 0; i < count; ++i) args[i + 5] = command[i];
    execvp(args[0], args);
    int error = errno;
    free(args);
    errno = error;
    return -1;
}

/* Runs in the client's filesystem and credentials, not the X server's. */
static int transfer(int fd, void *data, size_t size, int writing) {
    char *p = data;
    while (size) {
        ssize_t n = writing ? send(fd, p, size, MSG_NOSIGNAL) : read(fd, p, size);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return -1;
        p += n;
        size -= (size_t)n;
    }
    return 0;
}

static int reply(int socket, int fd, int error) {
    unsigned char status = error > 0 && error < 256 ? (unsigned char)error : fd < 0 ? EIO : 0;
    struct iovec io = {&status, 1};
    union { struct cmsghdr align; char bytes[CMSG_SPACE(sizeof(int))]; } ancillary = {0};
    struct msghdr message = {.msg_iov = &io, .msg_iovlen = 1};
    if (fd >= 0) {
        message.msg_control = ancillary.bytes;
        message.msg_controllen = sizeof(ancillary.bytes);
        struct cmsghdr *c = CMSG_FIRSTHDR(&message);
        c->cmsg_level = SOL_SOCKET;
        c->cmsg_type = SCM_RIGHTS;
        c->cmsg_len = CMSG_LEN(sizeof(int));
        memcpy(CMSG_DATA(c), &fd, sizeof(fd));
    }
    ssize_t n;
    do { n = sendmsg(socket, &message, MSG_NOSIGNAL); } while (n < 0 && errno == EINTR);
    return n == 1 ? 0 : -1;
}

struct imports {
    char directory[PATH_MAX];
    unsigned count;
    uint64_t bytes;
    int terminal;
    int documents;
    int lock_plus_one;
};

/* Consume fd on both outcomes; fdopendir only takes ownership on success. */
static DIR *take_directory(int fd) {
    if (fd < 0) return NULL;
    DIR *dir = fdopendir(fd);
    if (!dir) {
        int saved = errno;
        close(fd);
        errno = saved;
    }
    return dir;
}

/* All mutations stay beneath the owned directory, including after guest edits. */
static int remove_tree(int parent, const char *name) {
    int fd = openat(parent, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) return unlinkat(parent, name, 0) && errno != ENOENT ? -1 : 0;
    DIR *dir = take_directory(fd);
    if (!dir) return -1;
    int result = 0;
    struct dirent *entry;
    while ((entry = readdir(dir))) {
        if (!strcmp(entry->d_name, ".") || !strcmp(entry->d_name, "..")) continue;
        if (remove_tree(fd, entry->d_name)) result = -1;
    }
    closedir(dir);
    return unlinkat(parent, name, AT_REMOVEDIR) ? -1 : result;
}

static int ensure_directory(struct imports *files) {
    if (*files->directory) return 0;
    const char *temporary = getenv("TMPDIR");
    if (!temporary || temporary[0] != '/') temporary = "/tmp";
    int parent = -1;
    if (files->terminal) {
        parent = open(temporary, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
        if (parent < 0) return -1;
        /* Serialize admission with orphan collection, not with file transfers. */
        if (flock(parent, LOCK_EX)) { close(parent); return -1; }
        DIR *dir = take_directory(fcntl(parent, F_DUPFD_CLOEXEC, 0));
        if (dir) {
            struct dirent *entry;
            while ((entry = readdir(dir))) {
                if (strncmp(entry->d_name, "magicdesk-terminal.", 19) || strlen(entry->d_name) != 25) continue;
                int owner = openat(parent, entry->d_name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
                if (owner < 0) continue;
                if (!flock(owner, LOCK_EX | LOCK_NB)) remove_tree(parent, entry->d_name);
                close(owner);
            }
            closedir(dir);
        }
    }
    if (snprintf(files->directory, sizeof(files->directory), "%s/%s.XXXXXX", temporary,
            files->terminal ? "magicdesk-terminal" : "magicdesk-content")
            >= (int)sizeof(files->directory) || !mkdtemp(files->directory)) {
        files->directory[0] = 0;
        if (parent >= 0) close(parent);
        return -1;
    }
    if (files->terminal) {
        int fd = open(files->directory, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
        if (fd < 0 || flock(fd, LOCK_EX | LOCK_NB)) {
            if (fd >= 0) close(fd);
            rmdir(files->directory); files->directory[0] = 0; close(parent); return -1;
        }
        files->lock_plus_one = fd + 1;
        close(parent);
    }
    return 0;
}

static int path_reply(int socket, const char *path) {
    uint32_t length = (uint32_t)strlen(path);
    unsigned char response[] = {0, length >> 24, length >> 16, length >> 8, length};
    return transfer(socket, response, sizeof(response), 1) || transfer(socket, (void *)path, length, 1) ? -1 : 0;
}

static int file_status(int socket, unsigned char status) {
    return transfer(socket, &status, 1, 1);
}

static void clear_imports(struct imports *files) {
    if (!*files->directory) return;
    int directory = open(files->directory, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    DIR *dir = take_directory(directory);
    if (dir) {
        struct dirent *entry;
        while ((entry = readdir(dir))) {
            if (strcmp(entry->d_name, ".") && strcmp(entry->d_name, "..")) remove_tree(directory, entry->d_name);
        }
        closedir(dir);
    }
    rmdir(files->directory);
    if (files->lock_plus_one) { close(files->lock_plus_one - 1); files->lock_plus_one = 0; }
}

static int receive_file(int socket, int fd, uint64_t size) {
    char buffer[65536];
    for (uint64_t copied = 0; copied < size;) {
        size_t count = size-copied > sizeof(buffer) ? sizeof(buffer) : (size_t)(size-copied);
        if (transfer(socket, buffer, count, 0)) return -1;
        size_t at = 0;
        while (at < count) {
            ssize_t n = write(fd, buffer+at, count-at);
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) return -1;
            at += (size_t)n;
        }
        copied += count;
    }
    return fsync(fd);
}

static int read_size(int socket, uint64_t *size) {
    unsigned char encoded[8];
    if (transfer(socket, encoded, sizeof(encoded), 0)) return -1;
    *size = 0;
    for (unsigned i = 0; i < sizeof(encoded); ++i) *size = (*size << 8) | encoded[i];
    return *size > 128ULL*1024*1024 ? -1 : 0;
}

static int relative_parent(struct imports *files, char *path, char **leaf) {
    if (ensure_directory(files) || !*path || *path == '/' || strchr(path, '\\')) return -1;
    int parent = open(files->directory, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    char *component = path;
    while (parent >= 0) {
        char *slash = strchr(component, '/');
        if (slash) *slash = 0;
        if (!*component || !strcmp(component, ".") || !strcmp(component, "..")) break;
        if (!slash) { *leaf = component; return parent; }
        int next = openat(parent, component, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
        close(parent);
        parent = next;
        component = slash + 1;
    }
    if (parent >= 0) close(parent);
    return -1;
}

static int mutate_import(int socket, int operation, char *path, struct imports *files) {
    uint64_t size = 0;
    if (operation == 4 && read_size(socket, &size)) return -1;
    char *leaf = NULL;
    int parent = relative_parent(files, path, &leaf);
    if (parent < 0) return file_status(socket, EIO);
    int result = -1;
    if (operation == 3) result = mkdirat(parent, leaf, 0700);
    else if (operation == 5) result = remove_tree(parent, leaf);
    else if (operation == 4) {
        int fd = openat(parent, leaf, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
        if (file_status(socket, fd < 0 ? EIO : 0)) {
            if (fd >= 0) { close(fd); unlinkat(parent, leaf, 0); }
            close(parent); return -1;
        }
        if (fd < 0) { close(parent); return 0; }
        result = receive_file(socket, fd, size);
        close(fd);
        if (result) unlinkat(parent, leaf, 0);
    }
    close(parent);
    /* A failed upload leaves unread body bytes; disconnect rather than reinterpret them. */
    if (operation == 4 && result) return -1;
    return file_status(socket, result ? EIO : 0);
}

static int import_file(int socket, const char *name, struct imports *files) {
    uint64_t size = 0;
    if (read_size(socket, &size)) return -1;
    if (!*name || strlen(name) > 240 || strchr(name, '/') || strchr(name, '\\') || !strcmp(name, ".") || !strcmp(name, "..")
            || size > 128ULL*1024*1024 || size > 256ULL*1024*1024-files->bytes || files->count == 128) return -1;
    if (ensure_directory(files)) return -1;
    char container[PATH_MAX], path[PATH_MAX];
    if (snprintf(container, sizeof(container), "%s/%u", files->directory, files->count) >= (int)sizeof(container)
            || snprintf(path, sizeof(path), "%s/%s", container, name) >= (int)sizeof(path)
            || mkdir(container, 0700)) return -1;
    int fd = open(path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (fd < 0) {
        rmdir(container); return -1;
    }
    int r = receive_file(socket, fd, size);
    close(fd);
    if (r) {
        unlink(path);
        rmdir(container); return r;
    }
    files->count++; files->bytes += size;
    return path_reply(socket, path);
}

/*
 * Documents mode serves a file browser: paths are absolute guest paths or "~"-relative to the
 * user's home, resolved here with the user's own credentials and permissions.
 */
static const char *home_directory(void) {
    const char *home = getenv("HOME");
    if (home && home[0] == '/') return home;
    struct passwd *entry = getpwuid(getuid());
    return entry && entry->pw_dir && entry->pw_dir[0] == '/' ? entry->pw_dir : "/";
}

static int document_path(const char *path, char *resolved, size_t size) {
    if (path[0] == '/') return snprintf(resolved, size, "%s", path) >= (int)size ? -1 : 0;
    if (path[0] != '~' || (path[1] && path[1] != '/')) return -1;
    const char *home = home_directory();
    if (!strcmp(home, "/") && path[1]) home = "";
    return snprintf(resolved, size, "%s%s", home, path + 1) >= (int)size ? -1 : 0;
}

static void put_u32(unsigned char *at, uint32_t value) {
    at[0] = value >> 24; at[1] = value >> 16; at[2] = value >> 8; at[3] = value;
}

static void put_u64(unsigned char *at, uint64_t value) {
    for (int i = 7; i >= 0; --i) { at[i] = (unsigned char)value; value >>= 8; }
}

/* name length, name, type ('d', 'f' or 'o'), size, modification milliseconds, writable */
static int document_record(int socket, const char *name, const struct stat *st, int writable) {
    size_t length = strlen(name);
    unsigned char header[4], fields[18];
    put_u32(header, (uint32_t)length);
    fields[0] = S_ISDIR(st->st_mode) ? 'd' : S_ISREG(st->st_mode) ? 'f' : 'o';
    put_u64(fields + 1, st->st_size < 0 ? 0 : (uint64_t)st->st_size);
    put_u64(fields + 9, (uint64_t)st->st_mtim.tv_sec * 1000 + (uint64_t)(st->st_mtim.tv_nsec / 1000000));
    fields[17] = writable ? 1 : 0;
    return transfer(socket, header, sizeof(header), 1) || transfer(socket, (void *)name, length, 1)
            || transfer(socket, fields, sizeof(fields), 1) ? -1 : 0;
}

static int list_documents(int socket, const char *path) {
    int fd = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    int error = fd < 0 ? errno : 0;
    DIR *dir = take_directory(fd);
    if (!dir && !error) error = errno ? errno : EIO;
    if (file_status(socket, error)) { if (dir) closedir(dir); return -1; }
    if (!dir) return 0;
    int result = 0;
    struct dirent *entry;
    while (!result && (entry = readdir(dir))) {
        if (!strcmp(entry->d_name, ".") || !strcmp(entry->d_name, "..")) continue;
        struct stat st;
        /* A link shows its target; a dangling one is listed as an other entry. */
        if (fstatat(fd, entry->d_name, &st, 0) && fstatat(fd, entry->d_name, &st, AT_SYMLINK_NOFOLLOW)) continue;
        if (S_ISLNK(st.st_mode)) st.st_mode = S_IFIFO;
        result = document_record(socket, entry->d_name, &st, !faccessat(fd, entry->d_name, W_OK, 0));
    }
    closedir(dir);
    unsigned char end[4] = {0};
    return result || transfer(socket, end, sizeof(end), 1) ? -1 : 0;
}

static int stat_document(int socket, const char *path) {
    struct stat st;
    if (stat(path, &st)) return file_status(socket, errno);
    const char *slash = strrchr(path, '/');
    const char *name = slash && slash[1] ? slash + 1 : "/";
    return file_status(socket, 0) || document_record(socket, name, &st, !access(path, W_OK)) ? -1 : 0;
}

static int open_document(int socket, const char *path) {
    unsigned char mode;
    if (transfer(socket, &mode, 1, 0)) return -1;
    static const int flags[] = {O_RDONLY, O_WRONLY | O_TRUNC, O_WRONLY | O_APPEND, O_RDWR, O_RDWR | O_TRUNC};
    if (mode >= sizeof(flags) / sizeof(*flags)) return reply(socket, -1, EINVAL);
    int fd = open(path, flags[mode] | O_NOCTTY | O_CLOEXEC);
    int error = fd < 0 ? errno : 0;
    struct stat st;
    if (fd >= 0 && (fstat(fd, &st) || !S_ISREG(st.st_mode))) { close(fd); fd = -1; error = EISDIR; }
    int result = reply(socket, fd, error);
    if (fd >= 0) close(fd);
    return result;
}

static int create_document(int socket, const char *path) {
    unsigned char kind;
    if (transfer(socket, &kind, 1, 0)) return -1;
    int result;
    if (kind == 1) result = mkdir(path, 0777);
    else {
        int fd = open(path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0666);
        result = fd < 0 ? -1 : close(fd);
    }
    return file_status(socket, result ? errno : 0);
}

static int delete_document(int socket, char *path) {
    char *slash = strrchr(path, '/');
    if (!slash || !slash[1] || slash == path) return file_status(socket, EPERM);
    *slash = 0;
    int parent = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    int result = parent < 0 ? -1 : remove_tree(parent, slash + 1);
    int error = result ? errno : 0;
    if (parent >= 0) close(parent);
    return file_status(socket, result ? (error ? error : EIO) : 0);
}

static int rename_document(int socket, const char *path) {
    unsigned char length[4];
    if (transfer(socket, length, sizeof(length), 0)) return -1;
    uint32_t size = (uint32_t)length[0] << 24 | (uint32_t)length[1] << 16 | (uint32_t)length[2] << 8 | length[3];
    char target[4097], resolved[PATH_MAX];
    if (!size || size >= sizeof(target) || transfer(socket, target, size, 0) || memchr(target, 0, size)) return -1;
    target[size] = 0;
    if (document_path(target, resolved, sizeof(resolved))) return file_status(socket, EINVAL);
    /* RENAME_NOREPLACE: a name collision fails instead of replacing another document. */
    long result = syscall(SYS_renameat2, AT_FDCWD, path, AT_FDCWD, resolved, 1U);
    return file_status(socket, result ? errno : 0);
}

static int serve_document(int socket, int operation, char *path) {
    char resolved[PATH_MAX];
    if (operation == 13) return path_reply(socket, home_directory());
    if (document_path(path, resolved, sizeof(resolved))) {
        /* Requests with operands must still consume them before the error. */
        if (operation == 9 || operation == 10) { unsigned char ignored; if (transfer(socket, &ignored, 1, 0)) return -1; }
        if (operation == 12) return -1;
        return operation == 9 ? reply(socket, -1, EINVAL) : file_status(socket, EINVAL);
    }
    switch (operation) {
      case 7: return list_documents(socket, resolved);
      case 8: return stat_document(socket, resolved);
      case 9: return open_document(socket, resolved);
      case 10: return create_document(socket, resolved);
      case 11: return delete_document(socket, resolved);
      case 12: return rename_document(socket, resolved);
      default: return -1;
    }
}

static int read_path_field(int socket, char *path, size_t capacity) {
    uint32_t length;
    if (transfer(socket, &length, sizeof(length), 0)) return -1;
    size_t size = ntohl(length);
    if (!size || size >= capacity || transfer(socket, path, size, 0) || memchr(path, 0, size)) return -1;
    path[size] = 0;
    return 0;
}

#include "magicdesk_documents.h"

static int serve(int socket, struct imports *files) {
    for (;;) {
        unsigned char operation;
        if (transfer(socket, &operation, 1, 0)) return 0;
        char path[4097];
        if (read_path_field(socket, path, sizeof(path))) return 1;
        if (files->documents) {
            if (operation < 7 || operation > 13 || serve_document(socket, operation, path)) return 1;
            continue;
        }
        if (operation == 6) {
            if (ensure_directory(files) ? file_status(socket, EIO) : path_reply(socket, files->directory)) return 1;
            continue;
        }
        if (operation >= 3 && operation <= 5) {
            if (mutate_import(socket, operation, path, files)) return 1;
            continue;
        }
        if (operation == 2) { if (import_file(socket, path, files)) return 1; continue; }
        if (operation != 1 || path[0] != '/') return 1;
        int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        int error = fd < 0 ? errno : 0;
        struct stat st;
        if (fd >= 0 && (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size < 0
                || st.st_size > 128LL * 1024 * 1024)) {
            close(fd); fd = -1; error = EINVAL;
        }
        int result = reply(socket, fd, error);
        if (fd >= 0) close(fd);
        if (result) return 1;
    }
}

static int run_worker_mode(int socket, pid_t parent, int terminal, int documents) {
    if (md_parent_socket_watch(socket, parent)) return 1;
    // EVENT_WAIT: file requests, channel closure or command death; either owner loss releases imports.
    struct imports files = {.terminal = terminal, .documents = documents};
    int result = serve(socket, &files);
    clear_imports(&files);
    return result;
}

static int run_worker(int socket, pid_t parent) {
    socket = md_child_detach(socket);
    return socket < 0 ? 1 : run_worker_mode(socket, parent, 0, 0);
}

static int connect_bridge(const char *endpoint, int terminal) {
    struct sockaddr_storage storage = {0};
    socklen_t size;
    int tcp = !strncmp(endpoint, "tcp:", 4);
    if (tcp) {
        char *end;
        long port = strtol(endpoint + 4, &end, 10);
        if (!terminal || *end || port < 1 || port > 65535) { errno = EINVAL; return -1; }
        struct sockaddr_in *address = (struct sockaddr_in *)&storage;
        address->sin_family = AF_INET;
        address->sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        address->sin_port = htons((uint16_t)port);
        size = sizeof(*address);
    } else {
        size = md_unix_address((struct sockaddr_un *)&storage, endpoint, 1);
        if (!size) return -1;
    }
    int fd = socket(storage.ss_family, SOCK_STREAM | SOCK_CLOEXEC, 0), one = 1;
    if (fd < 0) return -1;
    struct timeval timeout = {.tv_sec = 10};
    if (setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout))
            || setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout))
            || (tcp && setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one)))
            || connect(fd, (struct sockaddr *)&storage, size)) {
        int error = errno; close(fd); errno = error; return -1;
    }
    return fd;
}

int main(int argc, char **argv) {
    int at = 1;
    const char *protocol = NULL;
    int files = 1;
    int home = argc == 2 && !strcmp(argv[1], "--documents");
    int standalone = home || (argc == 2 && !strcmp(argv[1], "--serve"));
    int publication = argc == 4 && !strcmp(argv[1], "--documents")
            && (!strcmp(argv[2], "ro") || !strcmp(argv[2], "rw"));
    if (at < argc && !strcmp(argv[at], "--session")) {
        if (++at == argc) return 2;
        protocol = argv[at++];
        if (strcmp(protocol, "x11") && strcmp(protocol, "x11-routed") && strcmp(protocol, "wayland")) return 2;
        files = at < argc && !strcmp(argv[at], "--files");
        if (files) ++at;
    }
    if (!standalone && !publication && (at >= argc || strcmp(argv[at++], "--") || at == argc)) {
        fprintf(stderr, "Usage: guest helper [--session x11|x11-routed|wayland [--files]] -- PROGRAM ARG...\n"
                "       guest helper --serve | --documents [ro|rw DIRECTORY]\n");
        return 2;
    }
    if (!files) {
        exec_session(protocol, argc - at, argv + at);
        perror("Guest session");
        return 127;
    }
    const char *endpoint = getenv("MAGICDESK_GUEST_FILES_SOCKET");
    const char *token = getenv("MAGICDESK_GUEST_FILES_TOKEN");
    if (!endpoint || !token || strlen(token) != 64) {
        fprintf(stderr, "Guest file bridge requires its session environment and -- PROGRAM ARG...\n");
        return 2;
    }
    int socketFd = connect_bridge(endpoint, standalone && !home);
    if (socketFd < 0 || transfer(socketFd, (void *)token, 64, 1)) {
        perror("Guest file bridge connection"); return 1;
    }
    unsigned char accepted;
    if (transfer(socketFd, &accepted, 1, 0) || accepted != 0) {
        fprintf(stderr, "Guest file bridge authorization failed\n"); return 1;
    }
    struct timeval timeout = {0};
    if (setsockopt(socketFd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout))) return 1;
    unsetenv("MAGICDESK_GUEST_FILES_TOKEN");
    unsetenv("MAGICDESK_GUEST_FILES_SOCKET");
    if (publication) return serve_documents(socketFd, argv[3], !strcmp(argv[2], "rw"));
    if (standalone) return run_worker_mode(socketFd, getppid(), !home, home);
    pid_t parent = getpid();
    pid_t worker = fork();
    if (worker < 0) { perror("Guest file bridge fork"); return 1; }
    if (!worker) _exit(run_worker(socketFd, parent));
    close(socketFd);
    if (protocol) exec_session(protocol, argc - at, argv + at);
    else execvp(argv[at], argv + at);
    perror("Guest command");
    kill(worker, SIGTERM);
    return 127;
}
