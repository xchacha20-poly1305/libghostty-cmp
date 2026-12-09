/* pathdef.c for Zig cross-compiled Vim in libghostty-cmp demos. */
#include "vim.h"

char_u *default_vim_dir = (char_u *)"/usr/local/share/vim";
char_u *default_vimruntime_dir = (char_u *)"/usr/local/share/vim";
char_u *all_cflags = (char_u *)"zig cc -DFEAT_NORMAL -DHAVE_CONFIG_H";
char_u *all_lflags = (char_u *)"zig cc";
char_u *compiled_user = (char_u *)"libghostty-cmp";
char_u *compiled_sys = (char_u *)"demo";
