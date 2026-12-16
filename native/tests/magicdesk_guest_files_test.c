#define main guest_files_main
#include "../magicdesk_guest_files.c"
#undef main
#include <assert.h>
#include <poll.h>
#include <sys/wait.h>

static void send_request(int socket, unsigned char operation, const char *path) {
    unsigned length = (unsigned)strlen(path);
    unsigned char header[] = {operation, length >> 24, length >> 16, length >> 8, length};
    assert(!transfer(socket, header, sizeof(header), 1));
    assert(!transfer(socket, (void *)path, length, 1));
}

static void mutation(int socket, unsigned char operation, const char *path) {
    send_request(socket, operation, path);
    if (operation == 4) {
        unsigned char size[] = {0,0,0,0,0,0,0,4};
        assert(!transfer(socket, size, sizeof(size), 1));
        unsigned char admitted; assert(!transfer(socket, &admitted, 1, 0) && !admitted);
        assert(!transfer(socket, "body", 4, 1));
    }
    unsigned char status;
    assert(!transfer(socket, &status, 1, 0) && !status);
}

static void read_path(int socket, char path[4097]) {
    unsigned char reply[5]; assert(!transfer(socket, reply, sizeof(reply), 0));
    assert(!reply[0]);
    unsigned size = (unsigned)reply[1]<<24 | (unsigned)reply[2]<<16 | (unsigned)reply[3]<<8 | reply[4];
    assert(size && size <= 4096);
    assert(!transfer(socket, path, size, 0)); path[size] = 0;
}

static void terminal_files(const char *missing) {
    int regular = open("/dev/null", O_RDONLY | O_CLOEXEC);
    assert(regular >= 0);
    assert(take_directory(regular) == NULL && errno == ENOTDIR);
    assert(fcntl(regular, F_GETFD) < 0 && errno == EBADF);
    struct imports live = {.terminal = 1}, second = {.terminal = 1};
    assert(!ensure_directory(&live));
    char original[PATH_MAX]; strcpy(original, live.directory);
    assert(!ensure_directory(&second));
    assert(!access(original, F_OK)); // A second terminal must not prune a live owner.
    close(live.lock_plus_one - 1); live.lock_plus_one = 0;
    struct imports fresh = {.terminal = 1};
    assert(!ensure_directory(&fresh));
    assert(access(original, F_OK) && errno == ENOENT);
    clear_imports(&second); clear_imports(&fresh);

    struct imports paths = {0};
    assert(!ensure_directory(&paths));
    char bad1[] = "../escape", bad2[] = "safe//escape", bad3[] = "/absolute", *leaf;
    assert(relative_parent(&paths, bad1, &leaf) < 0);
    assert(relative_parent(&paths, bad2, &leaf) < 0);
    assert(relative_parent(&paths, bad3, &leaf) < 0);
    clear_imports(&paths);

    int sockets[2]; assert(!socketpair(AF_UNIX, SOCK_STREAM, 0, sockets));
    pid_t child = fork(); assert(child >= 0);
    if (!child) {
        close(sockets[0]); assert(!setenv("TMPDIR", missing, 1));
        _exit(run_worker_mode(sockets[1], getppid(), 1, 0));
    }
    close(sockets[1]);
    send_request(sockets[0], 6, ".");
    unsigned char unavailable;
    assert(!transfer(sockets[0], &unavailable, 1, 0) && unavailable);
    assert(!mkdir(missing, 0700));
    send_request(sockets[0], 6, ".");
    char root[4097]; read_path(sockets[0], root);
    for (unsigned char op = 3; op <= 5; ++op) {
        send_request(sockets[0], op, "missing/child");
        if (op == 4) {
            unsigned char size[] = {0,0,0,0,0,0,0,1};
            assert(!transfer(sockets[0], size, sizeof(size), 1));
        }
        unsigned char rejected;
        assert(!transfer(sockets[0], &rejected, 1, 0) && rejected);
    }
    mutation(sockets[0], 3, "one");
    mutation(sockets[0], 3, "one/folder");
    mutation(sockets[0], 4, "one/folder/a ' file");
    mutation(sockets[0], 3, "two");
    mutation(sockets[0], 4, "two/a ' file");
    char path[8192], target[8192];
    snprintf(path, sizeof(path), "%s/one/escape", root);
    snprintf(target, sizeof(target), "%s/two", root);
    assert(!symlink(target, path));
    mutation(sockets[0], 5, "one");
    snprintf(path, sizeof(path), "%s/two/a ' file", root);
    assert(!access(path, F_OK)); // Recursive removal never follows guest-created links.
    mutation(sockets[0], 5, "one"); // Idempotent after manual deletion.
    send_request(sockets[0], 4, "two/partial");
    unsigned char size[] = {0,0,0,0,0,0,0,9};
    assert(!transfer(sockets[0], size, sizeof(size), 1));
    unsigned char admitted; assert(!transfer(sockets[0], &admitted, 1, 0) && !admitted);
    assert(!transfer(sockets[0], "part", 4, 1));
    close(sockets[0]);
    int status; assert(waitpid(child, &status, 0) == child && WIFEXITED(status));
    assert(access(root, F_OK) && errno == ENOENT);
    assert(!rmdir(missing));
}

static void loopback_files(void) {
    assert(connect_bridge("tcp:0", 1) < 0 && errno == EINVAL);
    assert(connect_bridge("tcp:65536", 1) < 0 && errno == EINVAL);
    assert(connect_bridge("tcp:123x", 1) < 0 && errno == EINVAL);
    assert(connect_bridge("tcp:1234", 0) < 0 && errno == EINVAL);
    int listener = socket(AF_INET, SOCK_STREAM, 0); assert(listener >= 0);
    struct sockaddr_in address = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)};
    assert(!bind(listener, (struct sockaddr *)&address, sizeof(address)) && !listen(listener, 1));
    socklen_t length = sizeof(address);
    assert(!getsockname(listener, (struct sockaddr *)&address, &length));
    char endpoint[32], secret[65]; memset(secret, 'a', 64); secret[64] = 0;
    snprintf(endpoint, sizeof(endpoint), "tcp:%u", ntohs(address.sin_port));
    for (int rejected = 1; rejected >= 0; --rejected) {
        pid_t child = fork(); assert(child >= 0);
        if (!child) {
            close(listener);
            assert(!setenv("MAGICDESK_GUEST_FILES_SOCKET", endpoint, 1));
            assert(!setenv("MAGICDESK_GUEST_FILES_TOKEN", secret, 1));
            char *args[] = {"helper", "--serve", NULL};
            _exit(guest_files_main(2, args));
        }
        int peer = accept(listener, NULL, NULL); assert(peer >= 0);
        struct timeval timeout = {.tv_sec = 5};
        assert(!setsockopt(peer, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)));
        char hello[64]; assert(!transfer(peer, hello, sizeof(hello), 0) && !memcmp(hello, secret, 64));
        unsigned char result = (unsigned char)rejected;
        assert(!transfer(peer, &result, 1, 1));
        char root[4097] = "";
        if (!rejected) {
            send_request(peer, 6, "."); read_path(peer, root);
            mutation(peer, 3, "files"); mutation(peer, 4, "files/copy");
            mutation(peer, 5, "files");
        }
        close(peer);
        int status; assert(waitpid(child, &status, 0) == child && WIFEXITED(status));
        assert(WEXITSTATUS(status) == rejected);
        if (!rejected) assert(access(root, F_OK) && errno == ENOENT);
    }
    close(listener);
}

static int request(int socketFd, const char *path, int expected) {
    uint32_t size = (uint32_t)strlen(path);
    unsigned char header[] = {1, size >> 24, size >> 16, size >> 8, size};
    for (size_t i = 0; i < sizeof(header); i++) assert(!transfer(socketFd, header + i, 1, 1));
    assert(!transfer(socketFd, (void *)path, size, 1));
    unsigned char status;
    struct iovec io = {&status, 1};
    union { struct cmsghdr align; char bytes[CMSG_SPACE(sizeof(int))]; } ancillary = {0};
    struct msghdr message = {.msg_iov = &io, .msg_iovlen = 1,
            .msg_control = ancillary.bytes, .msg_controllen = sizeof(ancillary.bytes)};
    assert(recvmsg(socketFd, &message, 0) == 1);
    assert(status == expected);
    struct cmsghdr *c = CMSG_FIRSTHDR(&message);
    if (expected) { assert(!c); return -1; }
    assert(c && c->cmsg_type == SCM_RIGHTS && c->cmsg_len == CMSG_LEN(sizeof(int)));
    int fd;
    memcpy(&fd, CMSG_DATA(c), sizeof(fd));
    return fd;
}

static void document_status(int socket, int expected) {
    unsigned char status; assert(!transfer(socket, &status, 1, 0)); assert(status == expected);
}

static void document_operand(int socket, unsigned char operation, const char *path, unsigned char operand, int expected) {
    send_request(socket, operation, path);
    assert(!transfer(socket, &operand, 1, 1));
    document_status(socket, expected);
}

/* Reads records until the end marker; returns the count and the record named want. */
static int document_list(int socket, const char *want, unsigned char *type, uint64_t *size, unsigned char *writable) {
    int count = 0;
    for (;;) {
        unsigned char header[4]; assert(!transfer(socket, header, sizeof(header), 0));
        unsigned length = (unsigned)header[0]<<24 | (unsigned)header[1]<<16 | (unsigned)header[2]<<8 | header[3];
        if (!length) return count;
        char name[4097]; assert(length < sizeof(name));
        assert(!transfer(socket, name, length, 0)); name[length] = 0;
        unsigned char fields[18]; assert(!transfer(socket, fields, sizeof(fields), 0));
        count++;
        if (want && !strcmp(name, want)) {
            *type = fields[0]; *writable = fields[17]; *size = 0;
            for (int i = 1; i <= 8; ++i) *size = *size << 8 | fields[i];
        }
    }
}

static int document_open(int socket, const char *path, unsigned char mode, int expected) {
    send_request(socket, 9, path);
    assert(!transfer(socket, &mode, 1, 1));
    unsigned char status;
    struct iovec io = {&status, 1};
    union { struct cmsghdr align; char bytes[CMSG_SPACE(sizeof(int))]; } ancillary = {0};
    struct msghdr message = {.msg_iov = &io, .msg_iovlen = 1,
            .msg_control = ancillary.bytes, .msg_controllen = sizeof(ancillary.bytes)};
    assert(recvmsg(socket, &message, 0) == 1);
    assert(status == expected);
    struct cmsghdr *c = CMSG_FIRSTHDR(&message);
    if (expected) { assert(!c); return -1; }
    assert(c && c->cmsg_type == SCM_RIGHTS);
    int fd; memcpy(&fd, CMSG_DATA(c), sizeof(fd));
    return fd;
}

static void document_files(void) {
    char home[4096], path[4200], target[4200];
    snprintf(home, sizeof(home), "%s/guest-documents.XXXXXX", getenv("TMPDIR") ?: "/tmp");
    assert(mkdtemp(home));
    int sockets[2]; assert(!socketpair(AF_UNIX, SOCK_STREAM, 0, sockets));
    pid_t child = fork(); assert(child >= 0);
    if (!child) {
        close(sockets[0]); assert(!setenv("HOME", home, 1));
        _exit(run_worker_mode(sockets[1], getppid(), 0, 1));
    }
    close(sockets[1]);
    send_request(sockets[0], 13, "."); read_path(sockets[0], path);
    assert(!strcmp(path, home));
    document_operand(sockets[0], 10, "~/folder", 1, 0);
    document_operand(sockets[0], 10, "~/folder/a ' file", 0, 0);
    document_operand(sockets[0], 10, "~/folder/a ' file", 0, EEXIST);
    int fd = document_open(sockets[0], "~/folder/a ' file", 1, 0);
    assert(write(fd, "written", 7) == 7); close(fd);
    fd = document_open(sockets[0], "~/folder/a ' file", 2, 0);
    assert(write(fd, "!", 1) == 1); close(fd);
    snprintf(path, sizeof(path), "%s/folder/a ' file", home);
    fd = document_open(sockets[0], path, 0, 0);
    char bytes[16] = {0}; assert(read(fd, bytes, sizeof(bytes)) == 8 && !memcmp(bytes, "written!", 8)); close(fd);
    document_open(sockets[0], "~/folder", 0, EISDIR);
    document_open(sockets[0], "~/missing", 0, ENOENT);
    document_open(sockets[0], "relative", 0, EINVAL);
    unsigned char type = 0, writable = 0; uint64_t size = 0;
    send_request(sockets[0], 7, "~/folder"); document_status(sockets[0], 0);
    assert(document_list(sockets[0], "a ' file", &type, &size, &writable) == 1);
    assert(type == 'f' && size == 8 && writable);
    snprintf(path, sizeof(path), "%s/folder/dangling", home);
    assert(!symlink("/nonexistent/target", path));
    send_request(sockets[0], 7, "~/folder"); document_status(sockets[0], 0);
    assert(document_list(sockets[0], "dangling", &type, &size, &writable) == 2 && type == 'o');
    send_request(sockets[0], 7, "~/folder/a ' file"); document_status(sockets[0], ENOTDIR);
    send_request(sockets[0], 8, "~/folder"); document_status(sockets[0], 0);
    /* A stat reply is one record without an end marker. */
    unsigned char header[4]; assert(!transfer(sockets[0], header, sizeof(header), 0));
    unsigned length = (unsigned)header[3]; char name[64]; assert(length == 6);
    assert(!transfer(sockets[0], name, length, 0) && !memcmp(name, "folder", 6));
    unsigned char fields[18]; assert(!transfer(sockets[0], fields, sizeof(fields), 0) && fields[0] == 'd');
    /* Renaming never replaces an existing document. */
    document_operand(sockets[0], 10, "~/other", 0, 0);
    const char *renamed = "~/other";
    send_request(sockets[0], 12, "~/folder/a ' file");
    unsigned char encoded[4] = {0, 0, 0, (unsigned char)strlen(renamed)};
    assert(!transfer(sockets[0], encoded, 4, 1) && !transfer(sockets[0], (void *)renamed, strlen(renamed), 1));
    document_status(sockets[0], EEXIST);
    renamed = "~/moved";
    send_request(sockets[0], 12, "~/folder/a ' file");
    encoded[3] = (unsigned char)strlen(renamed);
    assert(!transfer(sockets[0], encoded, 4, 1) && !transfer(sockets[0], (void *)renamed, strlen(renamed), 1));
    document_status(sockets[0], 0);
    snprintf(target, sizeof(target), "%s/moved", home);
    assert(!access(target, F_OK));
    /* Recursive deletion removes a link, not its target. */
    snprintf(path, sizeof(path), "%s/folder/escape", home);
    assert(!symlink(target, path));
    send_request(sockets[0], 11, "~/folder"); document_status(sockets[0], 0);
    assert(!access(target, F_OK));
    snprintf(path, sizeof(path), "%s/folder", home);
    assert(access(path, F_OK) && errno == ENOENT);
    send_request(sockets[0], 11, "/"); document_status(sockets[0], EPERM);
    /* Import operations are not part of the documents protocol. */
    send_request(sockets[0], 6, ".");
    char end; assert(read(sockets[0], &end, 1) == 0);
    close(sockets[0]);
    int status; assert(waitpid(child, &status, 0) == child && WIFEXITED(status) && WEXITSTATUS(status) == 1);
    unlink(target); snprintf(path, sizeof(path), "%s/other", home); unlink(path); assert(!rmdir(home));
}

int main(void) {
    char directory[4096], file[4128], fifo[4128], link[4128], large[4128];
    snprintf(directory, sizeof(directory), "%s/guest-files.XXXXXX", getenv("TMPDIR") ?: "/tmp");
    assert(mkdtemp(directory));
    snprintf(file, sizeof(file), "%s/space ' file", directory);
    snprintf(fifo, sizeof(fifo), "%s/fifo", directory);
    snprintf(link, sizeof(link), "%s/link", directory);
    snprintf(large, sizeof(large), "%s/large", directory);
    int fd = open(file, O_WRONLY | O_CREAT | O_EXCL, 0600);
    assert(fd >= 0 && write(fd, "data", 4) == 4); close(fd);
    assert(!mkfifo(fifo, 0600)); assert(!symlink(file, link));
    fd = open(large, O_WRONLY | O_CREAT | O_EXCL, 0600);
    assert(fd >= 0 && !ftruncate(fd, 128LL * 1024 * 1024 + 1)); close(fd);
    int sockets[2]; assert(!socketpair(AF_UNIX, SOCK_STREAM, 0, sockets));
    int command_pipe[2]; assert(!pipe(command_pipe));
    pid_t worker = fork(); assert(worker >= 0);
    if (!worker) {
        sigset_t mask; sigemptyset(&mask); sigaddset(&mask, SIGTERM);
        assert(!sigprocmask(SIG_BLOCK, &mask, NULL));
        close(sockets[0]); _exit(run_worker(sockets[1], getppid()));
    }
    close(sockets[1]); close(command_pipe[1]);
    fd = request(sockets[0], link, 0);
    struct pollfd writer_gone = {.fd = command_pipe[0], .events = POLLIN};
    assert(poll(&writer_gone, 1, 1000) == 1 && (writer_gone.revents & POLLHUP));
    close(command_pipe[0]);
    assert(!unlink(file));
    char bytes[4]; assert(read(fd, bytes, sizeof(bytes)) == 4 && !memcmp(bytes, "data", 4)); close(fd);
    request(sockets[0], file, ENOENT);
    request(sockets[0], directory, EINVAL);
    request(sockets[0], fifo, EINVAL);
    request(sockets[0], large, EINVAL);
    const char *name = "copied ' file";
    unsigned length = (unsigned)strlen(name);
    unsigned char import[] = {2, 0, 0, 0, length};
    assert(!transfer(sockets[0], import, sizeof(import), 1));
    assert(!transfer(sockets[0], (void *)name, length, 1));
    unsigned char size[] = {0,0,0,0,0,0,0,4};
    assert(!transfer(sockets[0], size, sizeof(size), 1));
    assert(!transfer(sockets[0], "body", 4, 1));
    unsigned char response[5]; assert(!transfer(sockets[0], response, sizeof(response), 0));
    assert(!response[0]);
    length = (unsigned)response[1]<<24 | (unsigned)response[2]<<16 | (unsigned)response[3]<<8 | response[4];
    char imported[4097]; assert(length && length < sizeof(imported));
    assert(!transfer(sockets[0], imported, length, 0)); imported[length] = 0;
    assert(!strcmp(strrchr(imported, '/')+1, name));
    fd = request(sockets[0], imported, 0);
    assert(read(fd, bytes, 4) == 4 && !memcmp(bytes, "body", 4)); close(fd);
    assert(!kill(worker, SIGTERM));
    struct timeval stop_timeout = {.tv_sec = 2};
    assert(!setsockopt(sockets[0], SOL_SOCKET, SO_RCVTIMEO, &stop_timeout, sizeof(stop_timeout)));
    assert(read(sockets[0], bytes, sizeof(bytes)) == 0);
    close(sockets[0]);
    int status; assert(waitpid(worker, &status, 0) == worker && WIFEXITED(status) && !WEXITSTATUS(status));
    assert(access(imported, F_OK) < 0 && errno == ENOENT);
    unlink(fifo); unlink(link); unlink(large); rmdir(directory);
    terminal_files(directory);
    loopback_files();
    document_files();
    puts("Guest file descriptors: literal paths, symlinks, unlink, nonregular/large rejection, owner loss and documents verified");
}
