#pragma once

#include <errno.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

/* One fixed-size stream frame, optionally with one descriptor. */
static inline int md_send_fd_message(int socket, int fd, void *data, size_t size) {
    struct iovec io = {data, size};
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
    if (n >= 0 && (size_t)n != size) { errno = EIO; return -1; }
    return n < 0 ? -1 : 0;
}
/* One status byte: a descriptor on success, an errno and no descriptor on rejection. */
static inline int md_send_file(int socket, int fd, int error) {
    unsigned char status = error > 0 && error < 256 ? (unsigned char)error : fd < 0 ? EIO : 0;
    return md_send_fd_message(socket, fd, &status, 1);
}
