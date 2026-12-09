/*
 * Self-contained ncurses binary terminfo (term(5)) reader and termcap-ABI
 * implementation for Zig cross-compiled Vim (Linux/musl & Android/bionic).
 *
 * Supports:
 * - Legacy 16-bit (magic 0432 / 0x011a) and extended 32-bit (magic 01036 / 0x021e)
 *   compiled terminfo entries.
 * - Extended user-defined capabilities (Tc, Smulx, Setulc, BE, BD, PS, PE,
 *   RV, XM, Ss, Se, fe, fd, setrgbf, setrgbb, etc.).
 * - Terminfo parameterized string evaluation (tgoto / tparm stack machine).
 * - Padding-aware output (tputs).
 *
 * Licensed under the MIT License (see repository root LICENSE).
 */

#include <ctype.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

char PC = 0;
char *UP = NULL;
char *BC = NULL;
short ospeed = 0;

typedef struct {
    uint8_t *raw;
    size_t raw_len;

    int is_ext_num;
    int bool_count;
    int num_count;
    int str_count;
    int str_table_size;

    const uint8_t *bools;
    const uint8_t *nums;
    const uint8_t *str_offsets;
    const char *str_table;

    /* Extended user-defined capabilities */
    int ext_bool_count;
    int ext_num_count;
    int ext_str_count;
    const uint8_t *ext_bools;
    const uint8_t *ext_nums;
    const uint8_t *ext_str_offsets;
    const uint8_t *ext_name_offsets;
    const char *ext_str_table;
    size_t ext_str_table_len;
    const char *ext_names_base;
    size_t ext_names_len;
} TerminfoEntry;

static TerminfoEntry g_ti;

static int16_t read_i16(const uint8_t *p) {
    return (int16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

static int32_t read_i32(const uint8_t *p) {
    return (int32_t)((uint32_t)p[0]
        | ((uint32_t)p[1] << 8)
        | ((uint32_t)p[2] << 16)
        | ((uint32_t)p[3] << 24));
}

static int read_num_at(const uint8_t *base, int index, int is_ext_num) {
    if (is_ext_num) {
        return (int)read_i32(base + (size_t)index * 4);
    }
    return (int)read_i16(base + (size_t)index * 2);
}

static void free_terminfo(void) {
    free(g_ti.raw);
    memset(&g_ti, 0, sizeof(g_ti));
}

static int parse_terminfo(uint8_t *buf, size_t len) {
    if (len < 12) return 0;
    int16_t magic = read_i16(buf);
    int is_ext_num = 0;
    if (magic == 0x011a) {
        is_ext_num = 0;
    } else if (magic == 0x021e) {
        is_ext_num = 1;
    } else {
        return 0;
    }

    int names_size = read_i16(buf + 2);
    int bool_count = read_i16(buf + 4);
    int num_count = read_i16(buf + 6);
    int str_count = read_i16(buf + 8);
    int str_table_size = read_i16(buf + 10);
    if (names_size < 0 || bool_count < 0 || num_count < 0 || str_count < 0 || str_table_size < 0) {
        return 0;
    }

    size_t pos = 12 + (size_t)names_size;
    if (pos + (size_t)bool_count > len) return 0;
    const uint8_t *bools = buf + pos;
    pos += (size_t)bool_count;
    if (pos & 1) pos++;

    size_t num_elem_size = is_ext_num ? 4 : 2;
    if (pos + (size_t)num_count * num_elem_size > len) return 0;
    const uint8_t *nums = buf + pos;
    pos += (size_t)num_count * num_elem_size;

    if (pos + (size_t)str_count * 2 > len) return 0;
    const uint8_t *str_offsets = buf + pos;
    pos += (size_t)str_count * 2;

    if (pos + (size_t)str_table_size > len) return 0;
    const char *str_table = (const char *)(buf + pos);
    pos += (size_t)str_table_size;

    free_terminfo();
    g_ti.raw = buf;
    g_ti.raw_len = len;
    g_ti.is_ext_num = is_ext_num;
    g_ti.bool_count = bool_count;
    g_ti.num_count = num_count;
    g_ti.str_count = str_count;
    g_ti.str_table_size = str_table_size;
    g_ti.bools = bools;
    g_ti.nums = nums;
    g_ti.str_offsets = str_offsets;
    g_ti.str_table = str_table;

    /* Optional extended header */
    if (pos & 1) pos++;
    if (pos + 10 <= len) {
        int ext_bool = read_i16(buf + pos);
        int ext_num = read_i16(buf + pos + 2);
        int ext_str = read_i16(buf + pos + 4);
        int ext_str_cnt = read_i16(buf + pos + 6);
        int ext_last_off = read_i16(buf + pos + 8);
        pos += 10;

        if (ext_bool >= 0 && ext_num >= 0 && ext_str >= 0 && ext_str_cnt >= 0 && ext_last_off >= 0) {
            size_t ext_pos = pos;
            const uint8_t *eb = buf + ext_pos;
            ext_pos += (size_t)ext_bool;
            if (ext_pos & 1) ext_pos++;

            const uint8_t *en = buf + ext_pos;
            ext_pos += (size_t)ext_num * num_elem_size;

            const uint8_t *es = buf + ext_pos;
            ext_pos += (size_t)ext_str * 2;

            int total_ext_names = ext_bool + ext_num + ext_str;
            const uint8_t *ename_off = buf + ext_pos;
            ext_pos += (size_t)total_ext_names * 2;

            if (ext_pos <= len) {
                const char *est = (const char *)(buf + ext_pos);
                size_t est_len = len - ext_pos;

                /* Find where extended string values end and extended names begin. */
                size_t names_start = 0;
                for (int i = 0; i < ext_str; i++) {
                    int16_t off = read_i16(es + (size_t)i * 2);
                    if (off >= 0 && (size_t)off < est_len) {
                        size_t end = (size_t)off;
                        while (end < est_len && est[end] != '\0') end++;
                        if (end < est_len) end++;
                        if (end > names_start) names_start = end;
                    }
                }

                if (names_start <= est_len) {
                    g_ti.ext_bool_count = ext_bool;
                    g_ti.ext_num_count = ext_num;
                    g_ti.ext_str_count = ext_str;
                    g_ti.ext_bools = eb;
                    g_ti.ext_nums = en;
                    g_ti.ext_str_offsets = es;
                    g_ti.ext_name_offsets = ename_off;
                    g_ti.ext_str_table = est;
                    g_ti.ext_str_table_len = est_len;
                    g_ti.ext_names_base = est + names_start;
                    g_ti.ext_names_len = est_len - names_start;
                }
            }
        }
    }
    return 1;
}

static int try_load_file(const char *path) {
    FILE *fp = fopen(path, "rb");
    if (!fp) return 0;
    if (fseek(fp, 0, SEEK_END) != 0) {
        fclose(fp);
        return 0;
    }
    long sz = ftell(fp);
    if (sz <= 0 || sz > 65536) {
        fclose(fp);
        return 0;
    }
    rewind(fp);
    uint8_t *buf = (uint8_t *)malloc((size_t)sz);
    if (!buf) {
        fclose(fp);
        return 0;
    }
    size_t n = fread(buf, 1, (size_t)sz, fp);
    fclose(fp);
    if (n != (size_t)sz || !parse_terminfo(buf, n)) {
        free(buf);
        return 0;
    }
    return 1;
}

static int try_load_dir(const char *dir, const char *name) {
    if (!dir || !*dir || !name || !*name) return 0;
    char path[512];
    int n = snprintf(path, sizeof(path), "%s/%c/%s", dir, name[0], name);
    if (n > 0 && (size_t)n < sizeof(path) && try_load_file(path)) return 1;
    /* Darwin/hex layout fallback */
    n = snprintf(path, sizeof(path), "%s/%02x/%s", dir, (unsigned char)name[0], name);
    if (n > 0 && (size_t)n < sizeof(path) && try_load_file(path)) return 1;
    return 0;
}

int tgetent(char *bp, const char *name) {
    (void)bp;
    if (!name || !*name || strchr(name, '/') != NULL) return 0;

    const char *env_ti = getenv("TERMINFO");
    if (try_load_dir(env_ti, name)) return 1;

    const char *home = getenv("HOME");
    if (home && *home) {
        char home_ti[512];
        int n = snprintf(home_ti, sizeof(home_ti), "%s/.terminfo", home);
        if (n > 0 && (size_t)n < sizeof(home_ti) && try_load_dir(home_ti, name)) return 1;
    }

    const char *dirs = getenv("TERMINFO_DIRS");
    if (dirs && *dirs) {
        const char *p = dirs;
        while (*p) {
            const char *colon = strchr(p, ':');
            size_t dlen = colon ? (size_t)(colon - p) : strlen(p);
            if (dlen > 0 && dlen < 400) {
                char d[400];
                memcpy(d, p, dlen);
                d[dlen] = '\0';
                if (try_load_dir(d, name)) return 1;
            }
            if (!colon) break;
            p = colon + 1;
        }
    }

    if (try_load_dir("/usr/share/terminfo", name)) return 1;
    if (try_load_dir("/etc/terminfo", name)) return 1;
    if (try_load_dir("/lib/terminfo", name)) return 1;
    return 0;
}

typedef struct {
    const char name[3];
    int index;
} CapMap;

static const CapMap k_bool_map[] = {
    {"am", 1}, {"xs", 3}, {"xn", 4}, {"da", 11}, {"db", 12},
    {"ms", 14}, {"xo", 20}, {"ut", 28},
};

static const CapMap k_num_map[] = {
    {"co", 0}, {"li", 2}, {"Co", 13},
};

static const CapMap k_str_map[] = {
    {"cs", 3}, {"cl", 5}, {"ce", 6}, {"cd", 7}, {"cm", 10},
    {"vi", 13}, {"le", 14}, {"ve", 16}, {"nd", 17}, {"up", 19},
    {"vs", 20}, {"dl", 22}, {"ds", 23}, {"mb", 26}, {"md", 27},
    {"ti", 28}, {"mh", 30}, {"mr", 34}, {"so", 35}, {"us", 36},
    {"me", 39}, {"te", 40}, {"se", 43}, {"ue", 44}, {"vb", 45},
    {"fs", 47}, {"al", 53}, {"kb", 55}, {"kD", 59}, {"kd", 61},
    {"k1", 66}, {"k;", 67}, {"k2", 68}, {"k3", 69}, {"k4", 70},
    {"k5", 71}, {"k6", 72}, {"k7", 73}, {"k8", 74}, {"k9", 75},
    {"kh", 76}, {"kI", 77}, {"kl", 79}, {"kN", 81}, {"kP", 82},
    {"kr", 83}, {"ku", 87}, {"ke", 88}, {"ks", 89}, {"pc", 104},
    {"DL", 106}, {"AL", 110}, {"RI", 112}, {"sr", 130}, {"ts", 135},
    {"K1", 139}, {"K3", 140}, {"K4", 142}, {"K5", 143}, {"kB", 148},
    {"@7", 164}, {"%1", 168}, {"&8", 185}, {"*7", 194}, {"#2", 199},
    {"#4", 201}, {"%i", 210}, {"F1", 216}, {"F2", 217}, {"u6", 293},
    {"u7", 294}, {"u8", 295}, {"u9", 296}, {"op", 297}, {"Sf", 302},
    {"Sb", 303}, {"ZH", 311}, {"ZR", 321}, {"Km", 355}, {"AF", 359},
    {"AB", 360},
};

static int lookup_map(const CapMap *map, size_t count, const char *id) {
    if (!id) return -1;
    for (size_t i = 0; i < count; i++) {
        if (strcmp(map[i].name, id) == 0) return map[i].index;
    }
    return -1;
}

static const char *ext_name_at(int name_idx) {
    int total = g_ti.ext_bool_count + g_ti.ext_num_count + g_ti.ext_str_count;
    if (!g_ti.ext_name_offsets || name_idx < 0 || name_idx >= total) return NULL;
    int16_t off = read_i16(g_ti.ext_name_offsets + (size_t)name_idx * 2);
    if (off < 0 || (size_t)off >= g_ti.ext_names_len) return NULL;
    return g_ti.ext_names_base + off;
}

int tgetflag(const char *id) {
    if (!g_ti.raw || !id) return 0;
    int idx = lookup_map(k_bool_map, sizeof(k_bool_map) / sizeof(k_bool_map[0]), id);
    if (idx >= 0 && idx < g_ti.bool_count) {
        return g_ti.bools[idx] == 1 ? 1 : 0;
    }
    for (int i = 0; i < g_ti.ext_bool_count; i++) {
        const char *name = ext_name_at(i);
        if (name && strcmp(name, id) == 0) {
            return g_ti.ext_bools[i] == 1 ? 1 : 0;
        }
    }
    return 0;
}

int tgetnum(const char *id) {
    if (!g_ti.raw || !id) return -1;
    int idx = lookup_map(k_num_map, sizeof(k_num_map) / sizeof(k_num_map[0]), id);
    if (idx >= 0 && idx < g_ti.num_count) {
        int val = read_num_at(g_ti.nums, idx, g_ti.is_ext_num);
        return val >= 0 ? val : -1;
    }
    for (int i = 0; i < g_ti.ext_num_count; i++) {
        const char *name = ext_name_at(g_ti.ext_bool_count + i);
        if (name && strcmp(name, id) == 0) {
            int val = read_num_at(g_ti.ext_nums, i, g_ti.is_ext_num);
            return val >= 0 ? val : -1;
        }
    }
    return -1;
}

char *tgetstr(const char *id, char **area) {
    if (!g_ti.raw || !id) return NULL;
    const char *found = NULL;
    int idx = lookup_map(k_str_map, sizeof(k_str_map) / sizeof(k_str_map[0]), id);
    if (idx >= 0 && idx < g_ti.str_count) {
        int16_t off = read_i16(g_ti.str_offsets + (size_t)idx * 2);
        if (off >= 0 && off < g_ti.str_table_size) {
            found = g_ti.str_table + off;
        }
    }
    if (!found) {
        int name_base = g_ti.ext_bool_count + g_ti.ext_num_count;
        for (int i = 0; i < g_ti.ext_str_count; i++) {
            const char *name = ext_name_at(name_base + i);
            if (name && strcmp(name, id) == 0) {
                int16_t off = read_i16(g_ti.ext_str_offsets + (size_t)i * 2);
                if (off >= 0 && (size_t)off < g_ti.ext_str_table_len) {
                    found = g_ti.ext_str_table + off;
                }
                break;
            }
        }
    }
    if (!found) return NULL;
    if (area && *area) {
        size_t len = strlen(found) + 1;
        char *dst = *area;
        memcpy(dst, found, len);
        *area += len;
        return dst;
    }
    return (char *)found;
}

/* Terminfo parameterized string evaluator (tgoto swaps col/row -> p1=row, p2=col). */
char *tgoto(const char *cap, int col, int row) {
    static char out[512];
    if (!cap) return (char *)"";

    long params[9] = {row, col, 0, 0, 0, 0, 0, 0, 0};
    long stack[32];
    int sp = 0;
    long dyn_vars[26] = {0};
    static long static_vars[26] = {0};

    size_t oi = 0;
    const char *p = cap;

    while (*p && oi < sizeof(out) - 1) {
        if (*p != '%') {
            out[oi++] = *p++;
            continue;
        }
        p++;
        if (!*p) break;
        switch (*p) {
        case '%':
            out[oi++] = '%';
            p++;
            break;
        case 'i':
            params[0]++;
            params[1]++;
            p++;
            break;
        case 'p':
            p++;
            if (*p >= '1' && *p <= '9') {
                if (sp < 32) stack[sp++] = params[*p - '1'];
                p++;
            }
            break;
        case '{': {
            p++;
            long v = 0;
            int neg = 0;
            if (*p == '-') { neg = 1; p++; }
            while (isdigit((unsigned char)*p)) {
                v = v * 10 + (*p - '0');
                p++;
            }
            if (*p == '}') p++;
            if (sp < 32) stack[sp++] = neg ? -v : v;
            break;
        }
        case '\'':
            p++;
            if (*p) {
                if (sp < 32) stack[sp++] = (unsigned char)*p;
                p++;
                if (*p == '\'') p++;
            }
            break;
        case 'P':
            p++;
            if (*p >= 'a' && *p <= 'z') {
                dyn_vars[*p - 'a'] = sp > 0 ? stack[--sp] : 0;
                p++;
            } else if (*p >= 'A' && *p <= 'Z') {
                static_vars[*p - 'A'] = sp > 0 ? stack[--sp] : 0;
                p++;
            }
            break;
        case 'g':
            p++;
            if (*p >= 'a' && *p <= 'z') {
                if (sp < 32) stack[sp++] = dyn_vars[*p - 'a'];
                p++;
            } else if (*p >= 'A' && *p <= 'Z') {
                if (sp < 32) stack[sp++] = static_vars[*p - 'A'];
                p++;
            }
            break;
        case 'c': {
            long v = sp > 0 ? stack[--sp] : 0;
            out[oi++] = (char)(v ? v : 0x80);
            p++;
            break;
        }
        case 'd':
        case 'o':
        case 'x':
        case 'X': {
            char fmt[4] = {'%', 'l', *p, '\0'};
            long v = sp > 0 ? stack[--sp] : 0;
            int n = snprintf(out + oi, sizeof(out) - oi, fmt, v);
            if (n > 0) oi += (size_t)n < sizeof(out) - oi ? (size_t)n : sizeof(out) - oi - 1;
            p++;
            break;
        }
        case ':':
        case '0': case '1': case '2': case '3': case '4':
        case '5': case '6': case '7': case '8': case '9':
        case '.': {
            char fmt[32];
            size_t fi = 0;
            fmt[fi++] = '%';
            if (*p == ':') p++;
            while (*p && fi < sizeof(fmt) - 3 && !strchr("doxXs", *p)) {
                fmt[fi++] = *p++;
            }
            if (*p && strchr("doxX", *p)) {
                fmt[fi++] = 'l';
                fmt[fi++] = *p++;
                fmt[fi] = '\0';
                long v = sp > 0 ? stack[--sp] : 0;
                int n = snprintf(out + oi, sizeof(out) - oi, fmt, v);
                if (n > 0) oi += (size_t)n < sizeof(out) - oi ? (size_t)n : sizeof(out) - oi - 1;
            } else if (*p == 's') {
                p++;
            }
            break;
        }
        case '+':
        case '-':
        case '*':
        case '/':
        case 'm':
        case '&':
        case '|':
        case '^':
        case '=':
        case '>':
        case '<':
        case 'A':
        case 'O': {
            long b = sp > 0 ? stack[--sp] : 0;
            long a = sp > 0 ? stack[--sp] : 0;
            long r = 0;
            switch (*p) {
            case '+': r = a + b; break;
            case '-': r = a - b; break;
            case '*': r = a * b; break;
            case '/': r = b ? a / b : 0; break;
            case 'm': r = b ? a % b : 0; break;
            case '&': r = a & b; break;
            case '|': r = a | b; break;
            case '^': r = a ^ b; break;
            case '=': r = a == b; break;
            case '>': r = a > b; break;
            case '<': r = a < b; break;
            case 'A': r = a && b; break;
            case 'O': r = a || b; break;
            }
            if (sp < 32) stack[sp++] = r;
            p++;
            break;
        }
        case '!':
            if (sp > 0) stack[sp - 1] = !stack[sp - 1];
            p++;
            break;
        case '~':
            if (sp > 0) stack[sp - 1] = ~stack[sp - 1];
            p++;
            break;
        case '?':
            p++;
            break;
        case 't': {
            long cond = sp > 0 ? stack[--sp] : 0;
            p++;
            if (!cond) {
                int depth = 0;
                while (*p) {
                    if (*p == '%') {
                        p++;
                        if (*p == '?') depth++;
                        else if (*p == ';') {
                            if (depth == 0) { p++; break; }
                            depth--;
                        } else if (*p == 'e' && depth == 0) {
                            p++;
                            break;
                        }
                    }
                    if (*p) p++;
                }
            }
            break;
        }
        case 'e': {
            p++;
            int depth = 0;
            while (*p) {
                if (*p == '%') {
                    p++;
                    if (*p == '?') depth++;
                    else if (*p == ';') {
                        if (depth == 0) { p++; break; }
                        depth--;
                    }
                }
                if (*p) p++;
            }
            break;
        }
        case ';':
            p++;
            break;
        default:
            p++;
            break;
        }
    }

    out[oi] = '\0';
    return out;
}

int tputs(const char *str, int affcnt, int (*putc_fn)(int)) {
    (void)affcnt;
    if (!str || !putc_fn) return 0;
    const char *p = str;
    while (*p) {
        if (*p == '$' && p[1] == '<') {
            const char *end = strchr(p + 2, '>');
            if (end) {
                p = end + 1;
                continue;
            }
        }
        putc_fn((unsigned char)*p++);
    }
    return 0;
}
