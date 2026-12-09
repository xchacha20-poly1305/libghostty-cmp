const std = @import("std");

const vim_sources = [_][]const u8{
    "alloc.c",
    "arabic.c",
    "arglist.c",
    "autocmd.c",
    "beval.c",
    "blob.c",
    "blowfish.c",
    "buffer.c",
    "bufwrite.c",
    "change.c",
    "charset.c",
    "cindent.c",
    "clientserver.c",
    "clipboard.c",
    "cmdexpand.c",
    "cmdhist.c",
    "crypt.c",
    "crypt_zip.c",
    "debugger.c",
    "dict.c",
    "diff.c",
    "digraph.c",
    "drawline.c",
    "drawscreen.c",
    "edit.c",
    "eval.c",
    "evalbuffer.c",
    "evalfunc.c",
    "evalvars.c",
    "evalwindow.c",
    "ex_cmds.c",
    "ex_cmds2.c",
    "ex_docmd.c",
    "ex_eval.c",
    "ex_getln.c",
    "fileio.c",
    "filepath.c",
    "findfile.c",
    "float.c",
    "fold.c",
    "fuzzy.c",
    "gc.c",
    "getchar.c",
    "gui_xim.c",
    "hardcopy.c",
    "hardcopy_pango.c",
    "hardcopy_postscript.c",
    "hashtab.c",
    "help.c",
    "highlight.c",
    "if_cscope.c",
    "if_xcmdsrv.c",
    "image.c",
    "image_kitty.c",
    "image_sixel.c",
    "indent.c",
    "insexpand.c",
    "json.c",
    "linematch.c",
    "list.c",
    "locale.c",
    "logfile.c",
    "main.c",
    "map.c",
    "mark.c",
    "match.c",
    "mbyte.c",
    "memfile.c",
    "memline.c",
    "menu.c",
    "message.c",
    "misc1.c",
    "misc2.c",
    "mouse.c",
    "move.c",
    "normal.c",
    "ops.c",
    "option.c",
    "optionstr.c",
    "os_unix.c",
    "popupmenu.c",
    "popupwin.c",
    "profiler.c",
    "pty.c",
    "quickfix.c",
    "regexp.c",
    "register.c",
    "screen.c",
    "scriptfile.c",
    "search.c",
    "session.c",
    "sha256.c",
    "sign.c",
    "socketserver.c",
    "sound.c",
    "spell.c",
    "spellfile.c",
    "spellsuggest.c",
    "strings.c",
    "syntax.c",
    "tabpanel.c",
    "tag.c",
    "term.c",
    "terminal.c",
    "testing.c",
    "textformat.c",
    "textobject.c",
    "textprop.c",
    "time.c",
    "tuple.c",
    "typval.c",
    "ui.c",
    "undo.c",
    "usercmd.c",
    "userfunc.c",
    "version.c",
    "vim9class.c",
    "vim9cmds.c",
    "vim9compile.c",
    "vim9execute.c",
    "vim9expr.c",
    "vim9generics.c",
    "vim9instr.c",
    "vim9script.c",
    "vim9type.c",
    "viminfo.c",
    "window.c",
    "xdiff/xdiffi.c",
    "xdiff/xemit.c",
    "xdiff/xhistogram.c",
    "xdiff/xpatience.c",
    "xdiff/xprepare.c",
    "xdiff/xutils.c",
};

pub fn build(b: *std.Build) !void {
    const target = b.standardTargetOptions(.{});
    const optimize = b.standardOptimizeOption(.{});
    const vim_src_dir = b.option([]const u8, "vim-source", "Path to Vim's src/ directory") orelse
        "../build/vim/source/src";

    const auto_files = b.addWriteFiles();
    _ = auto_files.addCopyFile(b.path("config.h"), "auto/config.h");
    _ = auto_files.add("auto/osdef.h",
        \\/* POSIX declarations provided by libc headers; terminfo ABI from terminfo.c. */
        \\extern char PC;
        \\extern char *UP;
        \\extern char *BC;
        \\extern short ospeed;
        \\extern int tgetent(char *, char *);
        \\extern int tgetflag(char *);
        \\extern int tgetnum(char *);
        \\extern char *tgetstr(char *, char **);
        \\extern char *tgoto(char *, int, int);
        \\extern int tputs(char *, int, int (*)(int));
        \\
    );
    _ = auto_files.add("xdiff/.keep", "");

    const mod = b.createModule(.{
        .target = target,
        .optimize = optimize,
        .link_libc = true,
        .strip = optimize != .debug,
    });
    mod.addIncludePath(auto_files.getDirectory());
    mod.addIncludePath(auto_files.getDirectory().path(b, "xdiff"));
    mod.addIncludePath(.{ .cwd_relative = vim_src_dir });
    mod.addIncludePath(.{ .cwd_relative = b.pathJoin(&.{ vim_src_dir, "proto" }) });

    const cflags: []const []const u8 = &.{
        "-DHAVE_CONFIG_H",
        "-DFEAT_NORMAL",
        "-D_GNU_SOURCE",
        "-fno-strict-aliasing",
        "-Wno-everything",
    };

    mod.addCSourceFiles(.{
        .root = .{ .cwd_relative = vim_src_dir },
        .files = &vim_sources,
        .flags = cflags,
    });
    mod.addCSourceFile(.{
        .file = b.path("pathdef.c"),
        .flags = cflags,
    });
    mod.addCSourceFile(.{
        .file = b.path("terminfo.c"),
        .flags = &.{ "-std=c11", "-Wall", "-Wextra" },
    });

    const is_android = target.result.abi.isAndroid();
    const exe = b.addExecutable(.{
        .name = "vim",
        .root_module = mod,
        .linkage = if (is_android) .dynamic else .static,
    });

    if (is_android) {
        // Android 5.0+ requires PIE executables; Android 15+ devices may use 16 KB pages.
        exe.pie = true;
        exe.link_z_max_page_size = 16384;
        try @import("android.zig").addPaths(b, exe);
    }

    b.installArtifact(exe);
}
