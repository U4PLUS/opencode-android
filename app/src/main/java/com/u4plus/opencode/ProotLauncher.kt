package com.u4plus.opencode

import android.content.Context

/**
 * Command lines for the PRoot container. targetSdk 28 is required so the app may
 * execve() files under its own data directory.
 */
object ProotLauncher {
    private fun base(context: Context): List<String> {
        val files = context.filesDir.absolutePath
        val work = if (Installer.ensureWorkDir(context)) "/sdcard/opencode" else "/root"
        return listOf(
            "$files/usr/bin/proot",
            "--link2symlink",
            "-0",
            "--kill-on-exit",
            "-r", "$files/rootfs",
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "/sdcard",
            "-b", "/storage/emulated/0",
            "-b", "$files/etc/resolv.conf:/etc/resolv.conf",
            "-w", work
        )
    }

    fun terminalArgs(context: Context): Array<String> = (base(context) + listOf(
        "/usr/bin/env", "-i",
        "HOME=/root",
        "TERM=xterm-256color",
        "LANG=C.UTF-8",
        "PATH=/root/.opencode/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "/bin/sh", "-l"
    )).toTypedArray()

    fun serverArgs(context: Context, password: String): Array<String> = (base(context) + listOf(
        "/usr/bin/env", "-i",
        "HOME=/root",
        "TERM=xterm-256color",
        "LANG=C.UTF-8",
        "PATH=/root/.opencode/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "OPENCODE_PASSWORD=$password",
        "/bin/sh", "-c",
        "echo \$\$ > /root/.opencode/server.pid; exec /root/.opencode/bin/opencode serve --hostname 0.0.0.0 --port 4096"
    )).toTypedArray()

    fun env(context: Context): Array<String> {
        val files = context.filesDir.absolutePath
        return arrayOf(
            "PROOT_LOADER=$files/usr/libexec/proot/loader",
            "PROOT_TMP_DIR=$files/tmp",
            "LD_LIBRARY_PATH=$files/usr/lib",
            "PATH=/system/bin:/system/xbin",
            "HOME=/root"
        )
    }
}
