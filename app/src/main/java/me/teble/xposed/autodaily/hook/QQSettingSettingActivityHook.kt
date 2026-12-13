package me.teble.xposed.autodaily.hook

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.compose.foundation.ExperimentalFoundationApi
import com.github.kyuubiran.ezxhelper.utils.Hooker
import com.github.kyuubiran.ezxhelper.utils.findMethod
import com.github.kyuubiran.ezxhelper.utils.hookAfter
import me.teble.xposed.autodaily.BuildConfig
import me.teble.xposed.autodaily.R
import me.teble.xposed.autodaily.activity.module.ModuleActivity
import me.teble.xposed.autodaily.config.FormCommonSingleLineItem
import me.teble.xposed.autodaily.config.FormSimpleItem
import me.teble.xposed.autodaily.config.QQSettingSettingActivity
import me.teble.xposed.autodaily.config.QQSettingSettingFragment
import me.teble.xposed.autodaily.hook.annotation.MethodHook
import me.teble.xposed.autodaily.hook.base.BaseHook
import me.teble.xposed.autodaily.hook.base.ProcUtil
import me.teble.xposed.autodaily.hook.base.hostClassLoader
import me.teble.xposed.autodaily.hook.base.hostPackageName
import me.teble.xposed.autodaily.hook.base.load
import me.teble.xposed.autodaily.hook.proxy.activity.injectRes
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.dp2px
import me.teble.xposed.autodaily.utils.fieldValue
import me.teble.xposed.autodaily.utils.getFields
import me.teble.xposed.autodaily.utils.getMethods
import me.teble.xposed.autodaily.utils.invoke
import me.teble.xposed.autodaily.utils.invokeAs
import me.teble.xposed.autodaily.utils.new
import java.lang.reflect.Proxy
import java.util.List as JavaList

/**
 * @author teble
 * @date 2021/6/5 0:47
 * @description
 */
class QQSettingSettingActivityHook : BaseHook() {

    override val isCompatible: Boolean
        get() = ProcUtil.isMain

    override val enabled: Boolean
        get() = true

    @SuppressLint("DiscouragedApi")
    @ExperimentalFoundationApi
    @MethodHook("创建模块设置入口")
    private fun addModuleEntrance() {
        val hooker: Hooker = { param ->
            try {
                val clazz: Class<*> = load(FormSimpleItem) ?: load(FormCommonSingleLineItem)!!
                val obj = param.thisObject
                var isFragment = false
                val activity = if (obj is Activity) {
                    obj
                } else {
                    isFragment = true
                    obj.invoke("getActivity") as Activity
                }
                val entityRoot = LinearLayout(activity)
                val entityRootLayoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 1).apply {
                    topMargin = 20.dp2px(activity)
                }
                entityRoot.layoutParams = entityRootLayoutParams
                val entity = clazz.new(activity) as View
                injectRes(activity.resources)
                entity.invoke("setLeftText", activity.getString(R.string.app_name))
                entity.invoke("setRightText", BuildConfig.VERSION_NAME)
                entity.setOnClickListener {
                    try {
                        val intent = Intent(activity, ModuleActivity::class.java)
                        activity.startActivity(intent)
                    } catch (e: Exception) {
                        LogUtil.e(e)
                    }
                }
                entity.setOnLongClickListener {
                    true
                }
                val id: Int = activity.resources
                    .getIdentifier("account_switch", "id", activity.packageName)
                val viewGroup: ViewGroup = if (isFragment) {
                    obj.invokeAs<View>("findViewById", id)!!.parent as ViewGroup
                } else {
                    activity.findViewById<View>(id).parent as ViewGroup
                }
                entityRoot.addView(entity, entityRootLayoutParams)
                try {
                    (viewGroup.parent as ViewGroup).addView(
                        entityRoot, 0, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    )
                } catch (e: Throwable) {
                    viewGroup.addView(
                        entityRoot, 0, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    )
                }
            } catch (e: Resources.NotFoundException) {
                ToastUtil.send("是否更新模块后未重启QQ?")
            } catch (e: Throwable) {
                LogUtil.e(e)
                ToastUtil.send("创建入口失败")
            }
        }
        runCatching {
            findMethod(QQSettingSettingActivity) { name == "doOnCreate" }.hookAfter(52, hooker)
            findMethod(QQSettingSettingFragment) { name == "doOnCreateView" }.hookAfter(52, hooker)
        }
    }

    @SuppressLint("DiscouragedApi")
    @MethodHook("创建模块设置入口 for 8.9.70+")
    private fun addModuleEntranceForMainSettingFragment() {
        // 8.9.70+
        val cMainSettingFragment = load("com.tencent.mobileqq.setting.main.MainSettingFragment")
        cMainSettingFragment ?: return

        // 分别加载并注册，避免某一种设置页的适配失败阻断另一种入口。
        createEntry(load("com.tencent.mobileqq.setting.main.MainSettingConfigProvider"), false)
        // QQ 9.3.x 起 NewSettingConfigProvider 被混淆改名（9.3.75 实测为 setting.main.b），
        // 类名加载失败时从 MainSettingFragment 的字段反查真实类型
        var newEntry = load("Lcom/tencent/mobileqq/setting/main/NewSettingConfigProvider;")
        if (newEntry == null) {
            newEntry = findProviderFromFragment(cMainSettingFragment)
            newEntry?.let { LogUtil.i("入口提供者反查成功：$it") }
        }
        createEntry(newEntry, true)
    }

    private fun findProviderFromFragment(fragmentClass: Class<*>): Class<*>? {
        return runCatching {
            val providerBase = load("com.tencent.mobileqq.setting.processor.SettingConfigProvider")
                ?: return null
            fragmentClass.getFields(false)
                .map { it.type }
                .firstOrNull { it != providerBase && providerBase.isAssignableFrom(it) }
        }.onFailure {
            LogUtil.e(it)
        }.getOrNull()
    }

    private fun createEntry(settingConfigProviderClass: Class<*>?, isNewSetting: Boolean) {
        try {
            val providerClass = settingConfigProviderClass ?: return
            val methods = providerClass.getMethods(false)
            val cSimpleItemProcessor = methods.firstOrNull {
                LogUtil.d("param: ${it.parameterTypes.toList()}, ${it.returnType.name}")
                it.parameterTypes.size == 1 && it.parameterTypes[0] == Context::class.java
                        && it.returnType.name.startsWith("com.tencent.mobileqq.setting.processor")
            }?.returnType ?: load("Lcom/tencent/mobileqq/setting/processor/SimpleItemProcessor;")
            if (cSimpleItemProcessor == null) {
                LogUtil.w("未找到设置项类（SimpleItemProcessor），入口创建跳过")
                return
            }
            val cSimpleItemProcessorArgc = cSimpleItemProcessor.constructors.first {
                it.parameterTypes.size < 6 && it.parameterTypes[0] == Context::class.java
                        && it.parameterTypes[1] == Int::class.java
                        && it.parameterTypes[2] == CharSequence::class.java
                        && it.parameterTypes[3] == Int::class.java
                        && (it.parameterTypes.size < 5 || it.parameterTypes[4] == String::class.java)
            }.parameterTypes.size
            val buildMethod = methods.single {
                it.parameterTypes.size == 1 && it.parameterTypes[0] == Context::class.java
                        && it.returnType == List::class.java
            }
            val listeners = cSimpleItemProcessor.getMethods(false)
                .filter {
                    it.returnType == Void.TYPE && it.parameterTypes.size == 1
                            && it.parameterTypes[0].name == "kotlin.jvm.functions.Function0"
                }
                .sortedBy { it.name }
            LogUtil.d("listeners: $listeners")
            if (listeners.size > 2) {
                throw IllegalStateException("listeners.size > 2, count: ${listeners.size}")
            }
            val mSimpleItemProcessorOnClickListener = listeners.first()
            val hooker: Hooker = {
                val context = it.args.first() as Context
                val result = it.result as List<*>
                val resId: Int =
                    context.resources.getIdentifier("qui_tuning", "drawable", hostPackageName)
                injectRes()
                val item = cSimpleItemProcessor.new(
                    *listOf(
                        context,
                        R.id.setting2Activity_settingEntryItem,
                        "XAutoDaily",
                        resId,
                        ""
                    ).take(cSimpleItemProcessorArgc).toTypedArray()
                )
                val function0 = mSimpleItemProcessorOnClickListener.parameterTypes.first()
                val unit = hostClassLoader.loadClass("kotlin.Unit").fieldValue("INSTANCE")!!
                val proxy =
                    Proxy.newProxyInstance(hostClassLoader, arrayOf(function0)) { _, method, args ->
                        if (method.name == "invoke") {
                            try {
                                val intent = Intent(context, ModuleActivity::class.java)
                                context.startActivity(intent)
                            } catch (e: Exception) {
                                LogUtil.e(e)
                            }
                        }
                        unit
                    }
                mSimpleItemProcessorOnClickListener.invoke(item, proxy)
                val groupClass = result.first()!!::class.java
                LogUtil.d("groupClass: $groupClass")
                val constructor = groupClass.getConstructor(
                    JavaList::class.java,
                    CharSequence::class.java,
                    CharSequence::class.java,
                    Int::class.javaPrimitiveType,
                    hostClassLoader.loadClass("kotlin.jvm.internal.DefaultConstructorMarker")
                )
                val group = constructor.newInstance(listOf(item), null, null, 6, null)
                val insertIndex = if (isNewSetting) 1 else 0
                result.invoke("add", insertIndex, group)
            }
            buildMethod.hookAfter(hooker)
        } catch (e: Throwable) {
            LogUtil.e(e)
            ToastUtil.send("创建模块入口失败，如有需要临时通过模块本体的跳转进入设置界面")
        }
    }
}
