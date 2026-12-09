/* Generated-style config.h for cross-compiling Vim (FEAT_NORMAL) with Zig
 * for Linux/musl (unkernel aarch64) and Android/bionic (API 24+).
 * Uses Vim's built-in termlib.c and termcap entries (no external ncurses).
 */

#ifndef VIM_CONFIG_H
#define VIM_CONFIG_H

#define UNIX 1
#undef CASE_INSENSITIVE_FILENAME
#undef BACKSLASH_IN_FILENAME

#define SELECT_TYPE_ARG1 int
#define SELECT_TYPE_ARG234 (fd_set *)
#define SELECT_TYPE_ARG5 (struct timeval *)

#define HAVE_ISNAN 1
#define HAVE_ISINF 1

/* Types and sizes */
#define VIM_SIZEOF_INT 4
#define VIM_SIZEOF_LONG __SIZEOF_LONG__
#define SIZEOF_TIME_T __SIZEOF_LONG__
#define SIZEOF_OFF_T 8
#define RETSIGTYPE void
#define SIGRETURN return

/* Standard & POSIX headers */
#define STDC_HEADERS 1
#define HAVE_STDINT_H 1
#define HAVE_INTTYPES_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STRING_H 1
#define HAVE_STRINGS_H 1
#define HAVE_UNISTD_H 1
#define HAVE_FCNTL_H 1
#define HAVE_ERRNO_H 1
#define HAVE_LOCALE_H 1
#define HAVE_WCTYPE_H 1
#define HAVE_MATH_H 1
#define HAVE_PWD_H 1
#define HAVE_DIRENT_H 1
#define HAVE_UTIME_H 1
#define HAVE_POLL_H 1
#define HAVE_TERMIOS_H 1
#define HAVE_SYS_IOCTL_H 1
#define HAVE_SYS_SELECT_H 1
#define HAVE_SYS_TIME_H 1
#define HAVE_SYS_UTSNAME_H 1
#define HAVE_SYS_WAIT_H 1
#define HAVE_SYS_PARAM_H 1
#define HAVE_SYS_STATFS_H 1
#define HAVE_SYS_RESOURCE_H 1
#define HAVE_SYS_TYPES_H 1
#define HAVE_STDARG_H 1
#define TIME_WITH_SYS_TIME 1
#define SYS_SELECT_WITH_SYS_TIME 1

#ifndef __ANDROID__
#define HAVE_LANGINFO_H 1
#define HAVE_NL_LANGINFO 1
#endif

/* POSIX functions */
#define HAVE_CLOCK_GETTIME 1
#define HAVE_DUP2 1
#define HAVE_FCHDIR 1
#define HAVE_FCHMOD 1
#define HAVE_FCHOWN 1
#define HAVE_FSYNC 1
#define HAVE_FTRUNCATE 1
#define HAVE_GETCWD 1
#define HAVE_GETPWNAM 1
#define HAVE_GETPWUID 1
#define HAVE_GETRLIMIT 1
#define HAVE_GETTIMEOFDAY 1
#define HAVE_ISWUPPER 1
#define HAVE_LOCALTIME_R 1
#define HAVE_LSTAT 1
#define HAVE_MEMSET 1
#define HAVE_MKDTEMP 1
#define HAVE_NANOSLEEP 1
#define HAVE_POLL 1
#define HAVE_PUTENV 1
#define HAVE_READLINK 1
#define HAVE_REALPATH 1
#define HAVE_RENAME 1
#define HAVE_SELECT 1
#define HAVE_SETENV 1
#define HAVE_SETLOCALE 1
#define HAVE_SETPGID 1
#define HAVE_SETSID 1
#define HAVE_SIGACTION 1
#define HAVE_SIGALTSTACK 1
#define HAVE_SIGSETJMP 1
#define HAVE_SNPRINTF 1
#define HAVE_STRCASECMP 1
#define HAVE_STRERROR 1
#define HAVE_STRFTIME 1
#define HAVE_STRNCASECMP 1
#define HAVE_STRPBRK 1
#define HAVE_STRTOL 1
#define HAVE_SYSCONF 1
#define HAVE_TOWLOWER 1
#define HAVE_TOWUPPER 1
#define HAVE_TRUNCATE 1
#define HAVE_USLEEP 1
#define HAVE_UTIME 1
#define HAVE_UTIMES 1
#define HAVE_VSNPRINTF 1

/* Stat fields */
#define HAVE_ST_BLKSIZE 1
#define HAVE_STRUCT_STAT_ST_MTIM 1

/* Terminal handling: use native-vim/terminfo.c (real ncurses binary terminfo). */
#define HAVE_TGETENT 1
#define HAVE_OSPEED 1
#define HAVE_UP_BC_PC 1
#define TERMINFO 1

/* Runtime path fallback (overridden by $VIMRUNTIME at runtime) */
#define VIM_DEFAULT_VIM_DIR "/usr/local/share/vim"

#endif /* VIM_CONFIG_H */
