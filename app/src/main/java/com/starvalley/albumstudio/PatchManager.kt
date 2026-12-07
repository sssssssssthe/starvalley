package com.starvalley.albumstudio

import android.content.Context
import java.io.File

/**
 * 通过 root 下发注入文件并启动游戏（Frida Gadget + LD_PRELOAD wrap 属性）。
 *
 * 关键点：
 *  - gadget/配置/脚本位于是 /data/local/tmp/svpatch，SELinux 下需要改成 app 可读标签；
 *  - 注入属性只在本次启动生效，启动后约 20 秒自动清除（后台线程）；
 *  - 游戏进程退出后也会兜底清除属性。
 */
object PatchManager {

    const val GAME_PKG = "com.miHoYo.Planet"
    const val GAME_ACTIVITY = "com.miHoYo.Planet/com.mihoyo.combosdk.ComboSDKActivity"
    private const val REMOTE_DIR = "/data/local/tmp/svpatch"
    private const val GADGET = "libsvext.so"
    private const val GAME_FILES = "/sdcard/Android/data/$GAME_PKG/files"
    const val LOG_PATH = "$GAME_FILES/svpatch-log.txt"

    /** 注入属性值（供界面展示） */
    val wrapValue: String get() = "LD_PRELOAD=$REMOTE_DIR/$GADGET"

    data class Result(val ok: Boolean, val message: String, val detail: String = "")

    private val suCandidates = listOf(
        "su",
        "/system/bin/su",
        "/data/local/tmp/su",
        "/debug_ramdisk/su",
        "/system/xbin/su",
    )

    @Volatile
    private var cachedSu: String? = null

    private fun exec(cmd: String): Result {
        return runCatching {
            val p = ProcessBuilder("/system/bin/sh", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val out = p.inputStream.bufferedReader().readText().trim()
            val code = p.waitFor()
            Result(code == 0, out)
        }.getOrElse { Result(false, it.message ?: "执行失败") }
    }

    private fun probeSu(): String? {
        cachedSu?.let { return it }
        for (c in suCandidates) {
            val r = exec("$c -c id 2>&1")
            if (r.message.contains("uid=0")) {
                cachedSu = c
                return c
            }
        }
        return null
    }

    private fun su(script: String): Result {
        val bin = probeSu() ?: return Result(false, "无法执行 su（未授权）")
        return exec("$bin -c '${script.replace("'", "'\\''")}'")
    }

    fun hasRoot(): Boolean = probeSu() != null

    fun suPath(): String = probeSu() ?: "未找到"

    fun isGameInstalled(): Boolean = exec("pm list packages $GAME_PKG").message.contains(GAME_PKG)

    fun isGameRunning(): Boolean = su("pidof $GAME_PKG").message.isNotBlank()

    fun currentWrap(): String = su("getprop wrap.$GAME_PKG").message

    fun readLog(): String = su("cat $LOG_PATH 2>/dev/null").message

    fun clearWrap() {
        su("setprop wrap.$GAME_PKG ''")
    }

    private fun gameUid(): String? {
        val r = su("dumpsys package $GAME_PKG 2>/dev/null | grep -m1 userId=").message
        val m = Regex("userId=(\\d+)").find(r) ?: return null
        return m.groupValues[1]
    }

    /** 用游戏自己的 uid 实际读一次文件，验证 SELinux/DAC 是否放行。 */
    private fun canGameRead(uid: String, path: String): Boolean {
        val r = su("su $uid -c 'head -c 1 $path >/dev/null 2>&1 && echo READ_OK || echo READ_DENY'")
        return r.message.contains("READ_OK")
    }

    private fun stage(context: Context, payloads: Map<String, File>, masterMeta: String): File {
        val dir = File(context.cacheDir, "patch").apply {
            deleteRecursively()
            mkdirs()
        }
        // gadget 用中性文件名，APK 里是 xz 压缩，运行时解压
        val gadget = File(dir, GADGET)
        context.assets.open("libfrida-gadget.so.xz").use { input ->
            org.tukaani.xz.XZInputStream(input).use { xz ->
                gadget.outputStream().use { out -> xz.copyTo(out) }
            }
        }
        val script = File(dir, "hook.js")
        context.assets.open("starvalley_vk_patch.js").use { input ->
            script.outputStream().use { input.copyTo(it) }
        }
        val config = File(dir, "libsvext.config")
        config.writeText(
            "{\"interaction\":{\"type\":\"script\",\"path\":\"$REMOTE_DIR/hook.js\",\"on_change\":\"reload\"}}"
        )
        for ((name, f) in payloads) {
            f.copyTo(File(dir, "$name.rgba"), overwrite = true)
        }
        // 运行时缩放用的母图
        val payloadParent = payloads.values.firstOrNull()?.parentFile
        val masterSrc = payloadParent?.let { File(it, "master.rgba") }
        if (masterSrc != null && masterSrc.exists()) {
            masterSrc.copyTo(File(dir, "master.rgba"), overwrite = true)
        }
        File(dir, "master.txt").writeText(masterMeta)

        val apply = File(dir, "apply.sh")
        val p = dir.absolutePath
        apply.writeText(
            listOf(
                "#!/system/bin/sh",
                "REP=$REMOTE_DIR",
                "mkdir -p \$REP",
                "rm -f \$REP/libsvext.so \$REP/libsvext.config \$REP/hook.js \$REP/img_*.rgba \$REP/master.rgba \$REP/master.txt",
                "rm -f \$REP/libfrida-gadget.so \$REP/libfrida-gadget.config",
                "cp $p/$GADGET \$REP/",
                "cp $p/libsvext.config \$REP/",
                "cp $p/hook.js \$REP/",
                "cp $p/img_cache.rgba \$REP/",
                "cp $p/img_up.rgba \$REP/",
                "cp $p/img_tn.rgba \$REP/",
                "cp $p/master.rgba \$REP/",
                "cp $p/master.txt \$REP/",
                "chmod 755 \$REP",
                "chmod 644 \$REP/libsvext.config \$REP/hook.js \$REP/img_cache.rgba \$REP/img_up.rgba \$REP/img_tn.rgba \$REP/master.rgba \$REP/master.txt",
                "chmod 755 \$REP/$GADGET",
                "rm -f $LOG_PATH",
                "",
                "# 让普通 App 能读取：尝试常见的可读 SELinux 标签",
                "CTX=OK",
                "chcon u:object_r:apk_data_file:s0 \$REP \$REP/* 2>/dev/null || CTX=apk_data_file_fail",
                "test -r \$REP/hook.js || chcon u:object_r:system_file:s0 \$REP \$REP/* 2>/dev/null || true",
                "echo CTX=\$CTX",
                "",
                "setprop wrap.$GAME_PKG \"LD_PRELOAD=\$REP/$GADGET\"",
                "am force-stop $GAME_PKG",
                "sleep 1",
                "am start -n $GAME_ACTIVITY",
                "echo APPLIED",
            ).joinToString("\n") + "\n"
        )
        return dir
    }

    /** 清除注入属性：启动后 ~20s 自动清（后台线程），避免下次启动还带 gadget。 */
    private fun scheduleWrapClear() {
        Thread {
            try {
                Thread.sleep(20_000)
                clearWrap()
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * 应用自定义图并启动游戏。返回很快（进程起来即返回），属性清除在后台进行。
     * compatMode = true 时，若首次启动失败会临时 setenforce 0 重试一次。
     */
    fun apply(context: Context, payloads: Map<String, File>, masterMeta: String, compatMode: Boolean): Result {
        if (!hasRoot()) return Result(false, "未获得 root（请先在 root 管理器中授权）")
        if (!isGameInstalled()) return Result(false, "未安装 $GAME_PKG")
        val dir = stage(context, payloads, masterMeta)
        val res = su("sh ${dir.absolutePath}/apply.sh")
        val detail = StringBuilder(res.message)

        // 等游戏进程起来（最多 8 秒）
        var alive = false
        for (i in 0 until 16) {
            Thread.sleep(500)
            if (isGameRunning()) {
                alive = true
                break
            }
        }
        if (alive) {
            scheduleWrapClear()
            return Result(true, "已注入并启动游戏", detail.toString())
        }

        val crash = crashLog()
        detail.append("\n--- 启动失败日志 ---\n").append(crash.ifBlank { "(无)" })

        if (compatMode) {
            detail.append("\n[compat] 临时关闭 SELinux 后重试")
            su("setenforce 0")
            su("setprop wrap.$GAME_PKG \"LD_PRELOAD=$REMOTE_DIR/$GADGET\"; am force-stop $GAME_PKG; sleep 1; am start -n $GAME_ACTIVITY")
            var alive2 = false
            for (i in 0 until 40) {
                Thread.sleep(500)
                if (isGameRunning()) {
                    alive2 = true
                    break
                }
            }
            su("setprop wrap.$GAME_PKG ''")
            su("setenforce 1")
            if (alive2) {
                scheduleWrapClear()
                return Result(true, "兼容模式启动成功（SELinux 已恢复）", detail.toString())
            }
            detail.append("\n[compat] 重试后仍未存活\n").append(crashLog())
            return Result(false, "兼容模式下仍启动失败", detail.toString())
        }

        return Result(false, "游戏启动后闪退：多为 SELinux 拦截，请开启「兼容模式」重试", detail.toString())
    }

    private fun crashLog(): String = su(
        "logcat -d -t 600 2>/dev/null | grep -iE 'miHoYo.Planet|CANNOT LINK|linker|avc.*denied' | tail -n 30"
    ).message

    /** 关闭注入（清理属性与文件）。 */
    fun disable(): Result {
        val res = su("setprop wrap.$GAME_PKG ''; rm -rf $REMOTE_DIR; rm -f $LOG_PATH; echo CLEARED")
        return Result(res.ok, if (res.ok) "已关闭注入" else res.message)
    }

    fun diagnose(): String {
        val sb = StringBuilder()
        sb.append("su 路径: ").append(suPath()).append('\n')
        sb.append("run su id: ").append(exec("${suPath()} -c id 2>&1").message).append('\n')
        sb.append("getenforce: ").append(su("getenforce").message).append('\n')
        sb.append("游戏 uid: ").append(gameUid() ?: "?").append('\n')
        sb.append("svpatch 标签: ").append(su("ls -lZ $REMOTE_DIR 2>/dev/null | head -5").message).append('\n')
        val uid = gameUid()
        if (uid != null) {
            sb.append("游戏读 hook.js: ").append(if (canGameRead(uid, "$REMOTE_DIR/hook.js")) "OK" else "DENIED").append('\n')
            sb.append("游戏读 gadget: ").append(if (canGameRead(uid, "$REMOTE_DIR/$GADGET")) "OK" else "DENIED").append('\n')
        }
        sb.append("注入属性: ").append(currentWrap().ifBlank { "(空)" }).append('\n')
        sb.append("游戏存活: ").append(if (isGameRunning()) "是" else "否").append('\n')
        sb.append("pm: ").append(exec("pm list packages $GAME_PKG").message).append('\n')
        return sb.toString().trim()
    }
}
