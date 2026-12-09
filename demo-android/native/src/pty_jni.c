#define _GNU_SOURCE

#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <sys/wait.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

static void throw_io_exception(JNIEnv *env, const char *action, int err) {
    char msg[256];
    if (err != 0) {
        snprintf(msg, sizeof(msg), "%s: %s (errno=%d)", action, strerror(err), err);
    } else {
        snprintf(msg, sizeof(msg), "%s", action);
    }
    jclass cls = (*env)->FindClass(env, "java/io/IOException");
    if (cls != NULL) {
        (*env)->ThrowNew(env, cls, msg);
        (*env)->DeleteLocalRef(env, cls);
    }
}

static char *copy_jstring(JNIEnv *env, jstring jstr) {
    if (jstr == NULL) return NULL;
    const char *utf = (*env)->GetStringUTFChars(env, jstr, NULL);
    if (utf == NULL) return NULL;
    char *dup = strdup(utf);
    (*env)->ReleaseStringUTFChars(env, jstr, utf);
    return dup;
}

static void free_string_array(char **arr, size_t count) {
    if (arr == NULL) return;
    for (size_t i = 0; i < count; i++) {
        free(arr[i]);
    }
    free(arr);
}

static int decode_wait_status(int status) {
    if (WIFEXITED(status)) {
        return WEXITSTATUS(status);
    }
    if (WIFSIGNALED(status)) {
        return 128 + WTERMSIG(status);
    }
    return -1;
}

static int compute_max_fd(void) {
    struct rlimit rl;
    if (getrlimit(RLIMIT_NOFILE, &rl) == 0 && rl.rlim_cur != RLIM_INFINITY && rl.rlim_cur > 0) {
        if (rl.rlim_cur > 65536) return 65536;
        return (int)rl.rlim_cur;
    }
    long sc = sysconf(_SC_OPEN_MAX);
    if (sc > 0) {
        if (sc > 65536) return 65536;
        return (int)sc;
    }
    return 1024;
}

static struct winsize make_winsize(jint cols, jint rows, jint width_px, jint height_px) {
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    ws.ws_xpixel = (unsigned short)(width_px > 0 ? width_px : 0);
    ws.ws_ypixel = (unsigned short)(height_px > 0 ? height_px : 0);
    return ws;
}

static jlongArray JNICALL native_open(
    JNIEnv *env,
    jclass cls,
    jstring j_shell_path,
    jstring j_cwd,
    jobjectArray j_envp,
    jint cols,
    jint rows,
    jint width_px,
    jint height_px
) {
    (void)cls;

    if (j_shell_path == NULL || j_cwd == NULL || j_envp == NULL) {
        throw_io_exception(env, "invalid arguments to nativeOpen", EINVAL);
        return NULL;
    }

    char *shell_path = copy_jstring(env, j_shell_path);
    char *cwd = copy_jstring(env, j_cwd);
    if (shell_path == NULL || cwd == NULL) {
        free(shell_path);
        free(cwd);
        if (!(*env)->ExceptionCheck(env)) {
            throw_io_exception(env, "out of memory copying strings", ENOMEM);
        }
        return NULL;
    }

    jsize env_len = (*env)->GetArrayLength(env, j_envp);
    char **envp = calloc((size_t)env_len + 1, sizeof(char *));
    if (envp == NULL) {
        free(shell_path);
        free(cwd);
        throw_io_exception(env, "out of memory allocating envp", ENOMEM);
        return NULL;
    }

    size_t env_count = 0;
    for (jsize i = 0; i < env_len; i++) {
        jstring item = (jstring)(*env)->GetObjectArrayElement(env, j_envp, i);
        if ((*env)->ExceptionCheck(env)) {
            free_string_array(envp, env_count);
            free(shell_path);
            free(cwd);
            return NULL;
        }
        if (item != NULL) {
            char *s = copy_jstring(env, item);
            (*env)->DeleteLocalRef(env, item);
            if (s == NULL) {
                free_string_array(envp, env_count);
                free(shell_path);
                free(cwd);
                if (!(*env)->ExceptionCheck(env)) {
                    throw_io_exception(env, "out of memory copying env entry", ENOMEM);
                }
                return NULL;
            }
            envp[env_count++] = s;
        }
    }
    envp[env_count] = NULL;

    int master_fd = open("/dev/ptmx", O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (master_fd < 0) {
        int err = errno;
        free_string_array(envp, env_count);
        free(shell_path);
        free(cwd);
        throw_io_exception(env, "open(/dev/ptmx) failed", err);
        return NULL;
    }

    char slave_path[128];
    if (grantpt(master_fd) != 0 || unlockpt(master_fd) != 0 ||
        ptsname_r(master_fd, slave_path, sizeof(slave_path)) != 0) {
        int err = errno;
        close(master_fd);
        free_string_array(envp, env_count);
        free(shell_path);
        free(cwd);
        throw_io_exception(env, "pty setup (grantpt/unlockpt/ptsname_r) failed", err);
        return NULL;
    }

    struct winsize ws = make_winsize(cols, rows, width_px, height_px);
    ioctl(master_fd, TIOCSWINSZ, &ws);

    int wakeup_fd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    if (wakeup_fd < 0) {
        int err = errno;
        close(master_fd);
        free_string_array(envp, env_count);
        free(shell_path);
        free(cwd);
        throw_io_exception(env, "eventfd failed", err);
        return NULL;
    }

    char *argv_buf[2] = { shell_path, NULL };
    int max_fd = compute_max_fd();

    pid_t pid = fork();
    if (pid < 0) {
        int err = errno;
        close(wakeup_fd);
        close(master_fd);
        free_string_array(envp, env_count);
        free(shell_path);
        free(cwd);
        throw_io_exception(env, "fork failed", err);
        return NULL;
    }

    if (pid == 0) {
        /* Strictly async-signal-safe child setup between fork() and execve(). */
        sigset_t empty_mask;
        sigemptyset(&empty_mask);
        sigprocmask(SIG_SETMASK, &empty_mask, NULL);

        static const int reset_sigs[] = {
            SIGPIPE, SIGINT, SIGQUIT, SIGTSTP, SIGTTIN, SIGTTOU, SIGHUP, SIGCHLD
        };
        struct sigaction sa;
        memset(&sa, 0, sizeof(sa));
        sa.sa_handler = SIG_DFL;
        sigemptyset(&sa.sa_mask);
        for (size_t i = 0; i < sizeof(reset_sigs) / sizeof(reset_sigs[0]); i++) {
            sigaction(reset_sigs[i], &sa, NULL);
        }

        if (setsid() < 0) {
            _exit(127);
        }

        int slave_fd = open(slave_path, O_RDWR);
        if (slave_fd < 0) {
            _exit(127);
        }

        ioctl(slave_fd, TIOCSCTTY, 0);
        ioctl(slave_fd, TIOCSWINSZ, &ws);

        struct termios tio;
        if (tcgetattr(slave_fd, &tio) == 0) {
#ifdef IUTF8
            tio.c_iflag |= IUTF8;
#endif
            tcsetattr(slave_fd, TCSANOW, &tio);
        }

        if (dup2(slave_fd, STDIN_FILENO) < 0 ||
            dup2(slave_fd, STDOUT_FILENO) < 0 ||
            dup2(slave_fd, STDERR_FILENO) < 0) {
            _exit(127);
        }

        for (int fd = 3; fd < max_fd; fd++) {
            close(fd);
        }

        if (chdir(cwd) != 0) {
            (void)chdir("/");
        }

        execve(shell_path, argv_buf, envp);
        _exit(127);
    }

    /* Parent */
    free_string_array(envp, env_count);
    free(shell_path);
    free(cwd);

    jlong result_vals[3] = { (jlong)master_fd, (jlong)wakeup_fd, (jlong)pid };
    jlongArray out = (*env)->NewLongArray(env, 3);
    if (out == NULL) {
        kill(-pid, SIGKILL);
        int status = 0;
        while (waitpid(pid, &status, 0) < 0 && errno == EINTR) {}
        close(wakeup_fd);
        close(master_fd);
        return NULL;
    }
    (*env)->SetLongArrayRegion(env, out, 0, 3, result_vals);
    return out;
}

static void JNICALL native_resize(
    JNIEnv *env,
    jclass cls,
    jint master_fd,
    jint cols,
    jint rows,
    jint width_px,
    jint height_px
) {
    (void)env;
    (void)cls;
    if (master_fd < 0) return;
    struct winsize ws = make_winsize(cols, rows, width_px, height_px);
    ioctl(master_fd, TIOCSWINSZ, &ws);
}

static jint JNICALL native_read(
    JNIEnv *env,
    jclass cls,
    jint master_fd,
    jint wakeup_fd,
    jbyteArray buf,
    jint offset,
    jint len
) {
    (void)cls;
    if (master_fd < 0 || buf == NULL || offset < 0 || len < 0) {
        return -1;
    }
    jsize buf_len = (*env)->GetArrayLength(env, buf);
    if (offset > buf_len || len > buf_len - offset) {
        return -1;
    }
    if (len == 0) {
        return 0;
    }

    struct pollfd fds[2];
    fds[0].fd = master_fd;
    fds[0].events = POLLIN;
    fds[0].revents = 0;
    fds[1].fd = wakeup_fd;
    fds[1].events = POLLIN;
    fds[1].revents = 0;

    nfds_t nfds = wakeup_fd >= 0 ? 2 : 1;

    for (;;) {
        int pr = poll(fds, nfds, -1);
        if (pr < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (nfds == 2 && (fds[1].revents & (POLLIN | POLLHUP | POLLERR | POLLNVAL))) {
            return -1;
        }
        if (fds[0].revents & POLLNVAL) {
            return -1;
        }
        if (fds[0].revents & (POLLIN | POLLHUP | POLLERR)) {
            uint8_t tmp[16384];
            size_t to_read = (size_t)len < sizeof(tmp) ? (size_t)len : sizeof(tmp);
            ssize_t n;
            do {
                n = read(master_fd, tmp, to_read);
            } while (n < 0 && errno == EINTR);

            if (n > 0) {
                (*env)->SetByteArrayRegion(env, buf, offset, (jsize)n, (const jbyte *)tmp);
                return (jint)n;
            }
            /* n == 0 (EOF) or n < 0 (EIO on Linux PTY slave close, etc.) */
            return -1;
        }
    }
}

static jint JNICALL native_write(
    JNIEnv *env,
    jclass cls,
    jint master_fd,
    jbyteArray buf,
    jint offset,
    jint len
) {
    (void)cls;
    if (master_fd < 0 || buf == NULL || offset < 0 || len < 0) {
        return -1;
    }
    jsize buf_len = (*env)->GetArrayLength(env, buf);
    if (offset > buf_len || len > buf_len - offset) {
        return -1;
    }
    if (len == 0) {
        return 0;
    }

    uint8_t tmp[4096];
    jint total = 0;
    while (total < len) {
        jint chunk = len - total;
        if ((size_t)chunk > sizeof(tmp)) {
            chunk = (jint)sizeof(tmp);
        }
        (*env)->GetByteArrayRegion(env, buf, offset + total, chunk, (jbyte *)tmp);
        if ((*env)->ExceptionCheck(env)) {
            return -1;
        }

        jint written = 0;
        while (written < chunk) {
            ssize_t n = write(master_fd, tmp + written, (size_t)(chunk - written));
            if (n < 0) {
                if (errno == EINTR) continue;
                return -1;
            }
            if (n == 0) {
                return total + written;
            }
            written += (jint)n;
        }
        total += chunk;
    }
    return total;
}

static void JNICALL native_wakeup(JNIEnv *env, jclass cls, jint wakeup_fd) {
    (void)env;
    (void)cls;
    if (wakeup_fd < 0) return;
    uint64_t one = 1;
    ssize_t r = write(wakeup_fd, &one, sizeof(one));
    (void)r;
}

static jint JNICALL native_close(
    JNIEnv *env,
    jclass cls,
    jint master_fd,
    jint wakeup_fd,
    jint child_pid
) {
    (void)env;
    (void)cls;

    if (wakeup_fd >= 0) {
        uint64_t one = 1;
        ssize_t r = write(wakeup_fd, &one, sizeof(one));
        (void)r;
    }

    int exit_code = -1;
    if (child_pid > 0) {
        pid_t pid = (pid_t)child_pid;
        kill(-pid, SIGHUP);

        int status = 0;
        int reaped = 0;
        struct timespec ts = { .tv_sec = 0, .tv_nsec = 10 * 1000 * 1000 }; /* 10ms */
        for (int i = 0; i < 20; i++) {
            pid_t r = waitpid(pid, &status, WNOHANG);
            if (r == pid) {
                exit_code = decode_wait_status(status);
                reaped = 1;
                break;
            }
            if (r < 0) {
                if (errno == EINTR) continue;
                /* ECHILD: already reaped */
                reaped = 1;
                break;
            }
            nanosleep(&ts, NULL);
        }

        if (!reaped) {
            kill(-pid, SIGKILL);
            pid_t r;
            do {
                r = waitpid(pid, &status, 0);
            } while (r < 0 && errno == EINTR);
            if (r == pid) {
                exit_code = decode_wait_status(status);
            }
        }
    }

    if (master_fd >= 0) {
        close(master_fd);
    }
    if (wakeup_fd >= 0) {
        close(wakeup_fd);
    }
    return (jint)exit_code;
}

static jint JNICALL native_wait_pid(JNIEnv *env, jclass cls, jint child_pid) {
    (void)env;
    (void)cls;
    if (child_pid <= 0) return -1;
    int status = 0;
    pid_t r;
    do {
        r = waitpid((pid_t)child_pid, &status, 0);
    } while (r < 0 && errno == EINTR);
    if (r != (pid_t)child_pid) return -1;
    return (jint)decode_wait_status(status);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK || env == NULL) {
        return JNI_ERR;
    }

    jclass cls = (*env)->FindClass(env, "io/github/xchacha20_poly1305/libghostty/demo/AndroidPty");
    if (cls == NULL) {
        return JNI_ERR;
    }

    static const JNINativeMethod methods[] = {
        {
            "nativeOpen",
            "(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;IIII)[J",
            (void *)native_open,
        },
        {
            "nativeResize",
            "(IIIII)V",
            (void *)native_resize,
        },
        {
            "nativeRead",
            "(II[BII)I",
            (void *)native_read,
        },
        {
            "nativeWrite",
            "(I[BII)I",
            (void *)native_write,
        },
        {
            "nativeWakeup",
            "(I)V",
            (void *)native_wakeup,
        },
        {
            "nativeClose",
            "(III)I",
            (void *)native_close,
        },
        {
            "nativeWaitPid",
            "(I)I",
            (void *)native_wait_pid,
        },
    };

    if ((*env)->RegisterNatives(env, cls, methods, (jint)(sizeof(methods) / sizeof(methods[0]))) != JNI_OK) {
        return JNI_ERR;
    }

    return JNI_VERSION_1_6;
}
