import { checkSupport, createKernel } from "unkernel/web";

export async function checkUnkernelSupport() {
  const report = await checkSupport();
  const problems = Array.isArray(report.problems) ? report.problems.join("; ") : "";
  return {
    ok: Boolean(report.ok),
    summary: problems,
  };
}

async function fetchDemoRootfs() {
  const response = await fetch("demo-rootfs.tar.gz");
  if (!response.ok) {
    throw new Error(`Failed to fetch demo-rootfs.tar.gz: HTTP ${response.status}`);
  }
  return new Uint8Array(await response.arrayBuffer());
}

async function installDemoRootfs(vm, tarballBytes) {
  const tar = await vm.spawn("tar", ["-xzf", "-", "-C", "/"], { pty: false });
  const drainStdout = tar.stdout ? tar.stdout.cancel().catch(() => {}) : Promise.resolve();
  const drainStderr = tar.stderr ? new Response(tar.stderr).text().catch(() => "") : Promise.resolve("");
  await new Response(tarballBytes).body.pipeTo(tar.stdin);
  const [end, , stderrText] = await Promise.all([tar.ended, drainStdout, drainStderr]);
  if (!end || end.type !== "exit" || end.code !== 0) {
    throw new Error(`Failed to extract demo-rootfs.tar.gz: ${JSON.stringify(end)} ${stderrText}`);
  }
}

export async function startUnkernelSession(cols, rows, onOutput, onExit, onProgress) {
  const rootfsPromise = fetchDemoRootfs();
  const vm = await createKernel({
    worker: true,
    cpus: 1,
    onProgress: onProgress
      ? (progress) => {
          try {
            const stage = progress && progress.stage ? String(progress.stage) : "";
            onProgress(stage);
          } catch {}
        }
      : undefined,
  });

  let pty;
  try {
    const tarballBytes = await rootfsPromise;
    await installDemoRootfs(vm, tarballBytes);
    pty = await vm.spawn("/bin/sh", ["-l"], {
      cols: cols > 0 ? cols : 80,
      rows: rows > 0 ? rows : 24,
      term: "xterm-ghostty",
      env: {
        COLORTERM: "truecolor",
        TERMINFO: "/usr/share/terminfo",
        VIMRUNTIME: "/usr/local/share/vim",
        EDITOR: "vim",
        PS1: "\\[\\033[32m\\]root@unkernel\\[\\033[0m\\]:\\[\\033[34m\\]\\w\\[\\033[0m\\]\\$ ",
      },
    });
  } catch (err) {
    try {
      await vm.stop();
    } catch {}
    throw err;
  }

  let closed = false;
  let exitReported = false;
  const reader = pty.output.getReader();

  const reportExit = (code) => {
    if (exitReported || closed) return;
    exitReported = true;
    try {
      onExit(code);
    } catch {}
  };

  (async () => {
    try {
      while (!closed) {
        const { value, done } = await reader.read();
        if (done) break;
        if (value && value.byteLength > 0 && !closed) {
          onOutput(new Int8Array(value.buffer, value.byteOffset, value.byteLength));
        }
      }
    } catch {
      // Stream cancelled or closed during shutdown.
    } finally {
      try {
        reader.releaseLock();
      } catch {}
    }
  })();

  pty.ended.then(
    (end) => {
      if (!end || end.type === "closed") return;
      if (end.type === "exit") {
        reportExit(end.code | 0);
      } else if (end.type === "signal") {
        reportExit(128 + (end.signal | 0));
      } else {
        reportExit(-1);
      }
    },
    () => {
      reportExit(-1);
    },
  );

  return {
    write(int8Data) {
      if (closed || !int8Data || int8Data.byteLength === 0) return;
      const bytes = new Uint8Array(int8Data.buffer, int8Data.byteOffset, int8Data.byteLength).slice();
      pty.write(bytes).catch(() => {});
    },
    resize(nextCols, nextRows, widthPx, heightPx) {
      if (closed) return;
      try {
        pty.resize(nextCols, nextRows, widthPx | 0, heightPx | 0);
      } catch {}
    },
    close() {
      if (closed) return;
      closed = true;
      try {
        reader.cancel().catch(() => {});
      } catch {}
      try {
        pty.close().catch(() => {});
      } catch {}
      try {
        vm.stop().catch(() => {});
      } catch {}
    },
  };
}
