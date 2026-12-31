/* SPDX-FileCopyrightText: 2026 Lebi
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL */
/* pam_phonesudo: type the password or touch the phone, whichever comes first.
 *
 * Runs `phonesudo auth` next to a normal password prompt. A verified approval
 * gives PAM_SUCCESS. A typed password is handed to the next module (pam_unix)
 * and never checked here. All network and crypto work stays in the helper
 * process, so a fault there cannot take sudo down. */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <security/pam_ext.h>
#include <security/pam_modules.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#define HELPER "/usr/local/bin/phonesudo"
#define CTRL_C 0x03

static const char *item(pam_handle_t *h, int type) {
    const void *v = NULL;
    return pam_get_item(h, type, &v) == PAM_SUCCESS && v ? v : "";
}

static pid_t start_helper(pam_handle_t *h, int status, int typing) {
    char user[300], service[300], tty[300];
    snprintf(user, sizeof user, "PAM_USER=%s", item(h, PAM_USER));
    snprintf(service, sizeof service, "PAM_SERVICE=%s", item(h, PAM_SERVICE));
    snprintf(tty, sizeof tty, "PAM_TTY=%s", item(h, PAM_TTY));
    /* With nowhere to type, do not keep a script waiting for an absent phone. */
    char *env[] = {user, service, tty, "PAM_TYPE=auth", typing ? NULL : "PHONESUDO_ONCE=1", NULL};
    char *argv[] = {"phonesudo", "auth", NULL};
    pid_t parent = getpid(), pid = fork();
    if (pid != 0) return pid;
    prctl(PR_SET_PDEATHSIG, SIGTERM);
    if (getppid() != parent) _exit(1);
    /* sudo runs PAM with some signals blocked or ignored; do not inherit that. */
    sigset_t none;
    sigemptyset(&none);
    signal(SIGTERM, SIG_DFL);
    sigprocmask(SIG_SETMASK, &none, NULL);
    setsid();
    int null = open("/dev/null", O_RDWR);
    dup2(status, 1);
    dup2(null, 0);
    dup2(null, 2);
    closefrom(3);
    if (setresgid(0, 0, 0) || setresuid(0, 0, 0)) _exit(1);
    execve(HELPER, argv, env);
    _exit(1);
}

/* Returns 1 if the helper exited with success, 0 if it failed. */
static int reap(pid_t pid) {
    int st = 1;
    while (waitpid(pid, &st, 0) < 0)
        if (errno != EINTR) return 0;
    return WIFEXITED(st) && WEXITSTATUS(st) == 0;
}

static int open_tty(pam_handle_t *h) {
    const char *name = item(h, PAM_TTY);
    if (strncmp(name, "/dev/pts/", 9) && strncmp(name, "/dev/tty", 8)) return -1;
    int fd = open(name, O_RDWR | O_NOCTTY | O_CLOEXEC | O_NOFOLLOW);
    /* A background job must not read from the terminal. */
    if (fd >= 0 && (!isatty(fd) || tcgetpgrp(fd) != getpgrp())) {
        close(fd);
        return -1;
    }
    return fd;
}

/* The prompt is a plain password prompt until the helper has reached the phone.
 * The helper sends what to add to it, one line at a time. */
static void prompt(pam_handle_t *h, int tty, const char *extra) {
    dprintf(tty, "\r\033[K[sudo] password for %s%s: ", item(h, PAM_USER), extra);
}

static void show_status(pam_handle_t *h, int tty, int status) {
    char buf[256];
    ssize_t n = read(status, buf, sizeof buf - 1);
    if (n <= 0) return;
    buf[n] = 0;
    if (buf[n - 1] == '\n') buf[--n] = 0;
    char *last = strrchr(buf, '\n');
    prompt(h, tty, last ? last + 1 : buf);
}

int pam_sm_authenticate(pam_handle_t *h, int flags, int argc, const char **argv) {
    (void)flags; (void)argc; (void)argv;
    if (geteuid() != 0 || access(HELPER, X_OK)) return PAM_IGNORE;
    int pipefd[2];
    if (pipe2(pipefd, O_CLOEXEC | O_NONBLOCK)) return PAM_IGNORE;
    int status = pipefd[0], tty = open_tty(h);
    pid_t pid = start_helper(h, pipefd[1], tty >= 0);
    close(pipefd[1]);
    int proc = pid > 0 ? (int)syscall(SYS_pidfd_open, pid, 0) : -1;
    if (pid < 0 || (proc < 0 && tty >= 0)) { /* Out of processes or files: password only. */
        if (pid > 0) {
            kill(pid, SIGKILL);
            reap(pid);
        }
        if (tty >= 0) close(tty);
        close(status);
        return PAM_IGNORE;
    }
    if (tty < 0) { /* No terminal to type in: the phone is the only option. */
        if (proc >= 0) close(proc);
        close(status);
        return reap(pid) ? PAM_SUCCESS : PAM_IGNORE;
    }

    /* The helper exits at once when this sudo must not ring the phone
     * (sudo -n, sudo -S, second try, not paired). Show no prompt of ours then. */
    struct pollfd quick = {proc, POLLIN, 0};
    if (poll(&quick, 1, 40) > 0) {
        close(status);
        close(proc);
        close(tty);
        return reap(pid) ? PAM_SUCCESS : PAM_IGNORE;
    }

    struct termios old, t;
    if (tcgetattr(tty, &old)) memset(&old, 0, sizeof old);
    t = old;
    /* Whole lines, no echo. Ctrl-C ends a line too, because sudo ignores the
     * signal while PAM is running. */
    t.c_lflag = (t.c_lflag | ICANON) & ~(ECHO | ECHONL | ISIG);
    t.c_cc[VEOL] = CTRL_C;
    tcsetattr(tty, TCSAFLUSH, &t);
    prompt(h, tty, "");

    char line[512];
    ssize_t n = 0;
    int result = PAM_IGNORE, helper = 1;
    for (;;) {
        struct pollfd p[3] = {{tty, POLLIN, 0}, {helper ? proc : -1, POLLIN, 0}, {helper ? status : -1, POLLIN, 0}};
        if (poll(p, 3, -1) < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (p[2].revents & POLLIN) show_status(h, tty, status);
        else if (p[1].revents) {
            helper = 0;
            if (reap(pid)) {
                result = PAM_SUCCESS;
                break;
            }
            /* Denied, timed out or not found: keep waiting for the password. */
        }
        if (p[0].revents) {
            n = read(tty, line, sizeof line - 1);
            if (n <= 0 || line[n - 1] == CTRL_C) {
                result = PAM_ABORT;
            } else {
                if (line[n - 1] == '\n') n--;
                line[n] = 0;
                pam_set_item(h, PAM_AUTHTOK, line);
            }
            break;
        }
    }
    explicit_bzero(line, sizeof line);
    tcsetattr(tty, TCSAFLUSH, &old);
    dprintf(tty, "\r\n");
    if (helper) { /* Hanging up also takes the popup off the phone. */
        kill(pid, SIGKILL);
        reap(pid);
    }
    close(status);
    close(proc);
    close(tty);
    return result;
}

int pam_sm_setcred(pam_handle_t *h, int flags, int argc, const char **argv) {
    (void)h; (void)flags; (void)argc; (void)argv;
    return PAM_IGNORE;
}
