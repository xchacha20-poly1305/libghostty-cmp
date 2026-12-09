const std = @import("std");

pub fn build(b: *std.Build) !void {
    const target = b.standardTargetOptions(.{});
    const optimize = b.standardOptimizeOption(.{});

    const mod = b.createModule(.{
        .target = target,
        .optimize = optimize,
        .link_libc = true,
        .strip = optimize != .debug,
    });
    mod.addCSourceFile(.{
        .file = b.path("src/pty_jni.c"),
        .flags = &.{ "-std=c11", "-Wall", "-Wextra", "-Werror" },
    });

    const lib = b.addLibrary(.{
        .name = "demo_pty_jni",
        .linkage = .dynamic,
        .root_module = mod,
    });
    if (target.result.ofmt == .elf) lib.setVersionScript(b.path("jni.map"));
    if (target.result.abi.isAndroid()) {
        // Android 15+ devices may use 16 KB pages.
        lib.link_z_max_page_size = 16384;
        try @import("android.zig").addPaths(b, lib);
    }
    b.installArtifact(lib);
}
