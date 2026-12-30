package io.github.wxgroup.reborn

import android.app.Application
import android.content.Context
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import io.github.wxgroup.reborn.core.HostPackages
import io.github.wxgroup.reborn.hook.ConversationGroupHook
import io.github.wxgroup.reborn.xp.XC_MethodHook
import io.github.wxgroup.reborn.xp.XC_MethodHook.MethodHookParam
import io.github.wxgroup.reborn.xp.XposedBridge
import io.github.wxgroup.reborn.xp.XposedHelpers

/**
 * libxposed 102 模块入口（替代旧的 XposedInit / IXposedHookLoadPackage）。
 *
 * 通用全适配：不限定 `com.tencent.mm`，而是按「微信类结构 + 包名形态」放行主微信、
 * 系统分身（多用户同包名）、改包名分身与虚拟空间里的微信；只排除子进程与模块自身。
 * 在 Application.attach 时拿到宿主 Context，再初始化分组 Hook（作用域由 Context 推导）。
 *
 * 入口通过 `META-INF/xposed/java_init.list` 声明（不再是 assets/xposed_init）。
 */
class MainHook : XposedModule() {

    private var processName: String? = null

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        processName = param.processName
    }

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        val pkg = param.packageName
        // 模块 App 自己不该被 hook
        if (pkg == "io.github.wxgroup" || pkg == "io.github.wxgroup.debug") return
        // :push / :appbrand / :tools 等子进程没有会话列表，不挂。
        // 虚拟空间里进程名通常是宿主包名（不含冒号），因此不会被这条误杀。
        val proc = processName
        if (proc != null && proc != pkg && proc.contains(":")) return
        // 按微信稳定类结构放行（并兼容包名形态），改包名分身同样能进来
        if (!HostPackages.isWeChatHost(pkg, param.defaultClassLoader)) return

        // 把框架接口交给薄封装，供 XposedBridge.hookMethod 使用
        XposedBridge.attach(this)

        try {
            XposedHelpers.findAndHookMethod(
                Application::class.java, "attach", Context::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val context = param.args[0] as? Context ?: return
                        XposedBridge.log("微信已加载，准备初始化分组 Hook (pkg=$pkg, proc=$proc)")
                        ConversationGroupHook().setup(context)
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("hook Application.attach 失败: ${t.message}")
        }
    }
}
