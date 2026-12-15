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
import me.teble.xposed.autodaily.hook.core.Hooker
import me.teble.xposed.autodaily.hook.core.findMethod
import me.teble.xposed.autodaily.hook.core.hookAfter
import me.teble.xposed.autodaily.hook.proxy.activity.injectRes
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.dp2px
import me.teble.xposed.autodaily.utils.fieldValue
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
                val obj = param.thisObject!!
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
        // 8.9.70+ / 9.x (含最新混淆版 QQ)
        val cMainSettingFragment = load("com.tencent.mobileqq.setting.main.MainSettingFragment")
        if (cMainSettingFragment == null) {
            LogUtil.i("未找到 MainSettingFragment，跳过新版设置入口注册")
            return
        }

        val providers = resolveSettingProviders(cMainSettingFragment)
        if (providers.isEmpty()) {
            LogUtil.w("未找到任何 MainSettingConfigProvider，无法注册新版设置入口")
            return
        }

        // 分别加载并注册，避免某一种设置页的适配失败阻断另一种入口。
        providers.forEach { (providerClass, isNewSetting) ->
            createEntry(providerClass, isNewSetting)
        }
    }

    private fun resolveSettingProviders(mainFragmentClass: Class<*>): List<Pair<Class<*>, Boolean>> {
        val providers = LinkedHashMap<String, Pair<Class<*>, Boolean>>()
        load("com.tencent.mobileqq.setting.main.MainSettingConfigProvider")?.let {
            providers[it.name] = it to false
        }
        load("Lcom/tencent/mobileqq/setting/main/NewSettingConfigProvider;")?.let {
            providers[it.name] = it to true
        }
        runCatching {
            hostClassLoader.loadClass("com.tencent.mobileqq.setting.main.NewSettingConfigProvider")
        }.getOrNull()?.let {
            providers.putIfAbsent(it.name, it to true)
        }
        inferSettingProvidersFromFragment(mainFragmentClass).forEach { inferred ->
            providers.putIfAbsent(inferred.name, inferred to true)
        }
        return providers.values.toList()
    }

    private fun createEntry(settingConfigProviderClass: Class<*>, isNewSetting: Boolean) {
        try {
            val buildMethod = findSettingBuildMethod(settingConfigProviderClass)
            if (buildMethod == null) {
                LogUtil.w("未找到 build(Context): List 方法，跳过: ${settingConfigProviderClass.name}")
                return
            }

            var cachedProcessor: SettingProcessorInfo? = null
            val hooker: Hooker = hook@{ param ->
                try {
                    val context = param.args.firstOrNull() as? Context ?: return@hook
                    val result = param.result as? List<*> ?: return@hook
                    if (result.isEmpty()) return@hook

                    val processor = cachedProcessor
                        ?: resolveSettingProcessorInfo(settingConfigProviderClass, result)
                            ?.also { cachedProcessor = it }
                    if (processor == null) {
                        LogUtil.w("无法识别 SimpleItemProcessor 类: ${settingConfigProviderClass.name}")
                        return@hook
                    }

                    val resId = context.resources
                        .getIdentifier("qui_tuning", "drawable", hostPackageName)
                        .takeIf { it != 0 }
                        ?: context.resources.getIdentifier("qui_setting", "drawable", hostPackageName)
                    runCatching {
                        injectRes(context.resources)
                        injectRes()
                    }.onFailure {
                        LogUtil.w("设置入口注入资源失败，继续创建入口: ${it.message}")
                    }

                    val item = createSettingProcessorItem(
                        processor = processor,
                        context = context,
                        itemId = R.id.setting2Activity_settingEntryItem,
                        title = "XAutoDaily",
                        iconResId = resId,
                    )

                    val function0 = processor.onClickMethod.parameterTypes.first()
                    val unit = hostClassLoader.loadClass("kotlin.Unit").fieldValue("INSTANCE")!!
                    val proxy =
                        Proxy.newProxyInstance(hostClassLoader, arrayOf(function0)) { _, method, _ ->
                            if (method.name == "invoke") {
                                try {
                                    val intent = Intent(context, ModuleActivity::class.java).apply {
                                        if (context !is Activity) {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    }
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    LogUtil.e(e)
                                }
                            }
                            unit
                        }
                    processor.onClickMethod.invoke(item, proxy)

                    val groupClass = result.firstNotNullOfOrNull { it?.javaClass } ?: return@hook
                    LogUtil.d("groupClass: $groupClass")
                    val group = createSettingGroup(groupClass, listOf(item))
                    val insertIndex = if (isNewSetting) minOf(1, result.size) else 0
                    val mutated = runCatching {
                        @Suppress("UNCHECKED_CAST")
                        (result as MutableList<Any?>).add(insertIndex, group)
                        true
                    }.getOrDefault(false)
                    if (!mutated) {
                        val copy = ArrayList<Any?>(result)
                        copy.add(insertIndex, group)
                        param.result = copy
                    }
                } catch (e: Throwable) {
                    LogUtil.e(e, "创建模块入口执行失败: ${settingConfigProviderClass.name}")
                    ToastUtil.send("创建模块入口失败，如有需要临时通过模块本体的跳转进入设置界面")
                }
            }
            buildMethod.hookAfter(hooker)
            LogUtil.i(
                "已注册设置入口 Hook: ${settingConfigProviderClass.name}.${buildMethod.name} (isNew=$isNewSetting)"
            )
        } catch (e: Throwable) {
            LogUtil.e(e)
            ToastUtil.send("创建模块入口失败，如有需要临时通过模块本体的跳转进入设置界面")
        }
    }

    private fun resolveSettingProcessorInfo(
        providerClass: Class<*>,
        buildResult: List<*>,
    ): SettingProcessorInfo? {
        // 1. 优先从 build() 实际返回分组中的元素动态识别（免受新版 QQ 混淆类名/DexKit 特征变动影响）。
        resolveProcessorInfoFromResult(buildResult)?.let { return it }

        // 2. 回退到静态方法返回类型与 DexKit 缓存查找。
        val fallbackClass = providerClass.getMethods(false).firstOrNull {
            it.parameterTypes.size == 1 && it.parameterTypes[0] == Context::class.java &&
                it.returnType.name.startsWith("com.tencent.mobileqq.setting.processor")
        }?.returnType ?: load("Lcom/tencent/mobileqq/setting/processor/SimpleItemProcessor;")

        return fallbackClass?.let(::buildSettingProcessorInfo)
    }

    internal data class SettingProcessorInfo(
        val clazz: Class<*>,
        val constructor: java.lang.reflect.Constructor<*>,
        val onClickMethod: java.lang.reflect.Method,
    )

    internal companion object {

        private const val DEFAULT_CONSTRUCTOR_MARKER = "kotlin.jvm.internal.DefaultConstructorMarker"

        internal fun createSettingProcessorItem(
            processor: SettingProcessorInfo,
            context: Context?,
            itemId: Int,
            title: CharSequence,
            iconResId: Int,
        ): Any {
            val params = processor.constructor.parameterTypes
            if (isDefaultArgsProcessorConstructor(params)) {
                val args = arrayOfNulls<Any?>(params.size)
                args[0] = context
                args[1] = itemId
                args[2] = title
                args[3] = iconResId
                // 对齐 QQ 9.5.0 SimpleItemProcessor(processor.i) 默认参数位掩码：跳过可选 redPointPath(bit 4 = 16)。
                args[params.size - 2] = if (params.size >= 7) 16 else 0
                args[params.size - 1] = null
                return processor.constructor.newInstance(*args)
            }

            if (params.size == 4) {
                return processor.constructor.newInstance(context, itemId, title, iconResId)
            }

            // QQ 9.5.0 中 processor.i.r() 仅当第 5 个参数 redPointPath == null 时使用标准右箭头配置，
            // 传入非空字符串会走红点分支；同时兼容旧版 QQ 可能对该参数做非空校验的情况。
            return try {
                processor.constructor.newInstance(context, itemId, title, iconResId, null)
            } catch (e: java.lang.reflect.InvocationTargetException) {
                val target = e.targetException
                if (target is NullPointerException || target is IllegalArgumentException) {
                    processor.constructor.newInstance(context, itemId, title, iconResId, "")
                } else {
                    throw e
                }
            }
        }

        internal fun createSettingGroup(
            groupClass: Class<*>,
            items: List<Any>,
            loader: ClassLoader? = groupClass.classLoader,
        ): Any {
            runCatching {
                val markerClass = (loader ?: ClassLoader.getSystemClassLoader())
                    .loadClass(DEFAULT_CONSTRUCTOR_MARKER)
                val ctor = groupClass.getConstructor(
                    JavaList::class.java,
                    CharSequence::class.java,
                    CharSequence::class.java,
                    Int::class.javaPrimitiveType,
                    markerClass,
                )
                return ctor.newInstance(items, null, null, 6, null)
            }
            val fallbackCtor = groupClass.declaredConstructors
                .filter { ctor ->
                    val params = ctor.parameterTypes
                    params.isNotEmpty() &&
                        JavaList::class.java.isAssignableFrom(params[0]) &&
                        params.drop(1).all { !it.isPrimitive }
                }
                .minByOrNull { it.parameterTypes.size }
                ?: throw NoSuchMethodException("No compatible setting group constructor in ${groupClass.name}")
            fallbackCtor.isAccessible = true
            val args = arrayOfNulls<Any?>(fallbackCtor.parameterTypes.size)
            args[0] = items
            for (i in 1 until fallbackCtor.parameterTypes.size) {
                if (CharSequence::class.java.isAssignableFrom(fallbackCtor.parameterTypes[i])) {
                    args[i] = ""
                }
            }
            return fallbackCtor.newInstance(*args)
        }

        internal fun inferSettingProvidersFromFragment(mainFragmentClass: Class<*>): List<Class<*>> {
            val nonStaticTypes = mainFragmentClass.declaredFields
                .asSequence()
                .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
                .map { it.type }
                .filter { !it.isPrimitive && it != String::class.java && it != Any::class.java }
                .distinct()
                .toList()

            val withBuild = nonStaticTypes.filter { findSettingBuildMethod(it) != null }
            if (withBuild.isNotEmpty()) return withBuild

            // 与 TCQT 一致：回退到首个非静态非 boolean 字段类型。
            return mainFragmentClass.declaredFields
                .firstOrNull {
                    !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                        it.type != Boolean::class.javaPrimitiveType
                }
                ?.type
                ?.let(::listOf)
                ?: emptyList()
        }

        internal fun findSettingBuildMethod(providerClass: Class<*>): java.lang.reflect.Method? {
            var current: Class<*>? = providerClass
            while (current != null && current != Any::class.java) {
                val candidates = current.declaredMethods.filter {
                    !it.isSynthetic && !it.isBridge &&
                        !java.lang.reflect.Modifier.isAbstract(it.modifiers) &&
                        it.parameterTypes.size == 1 &&
                        it.parameterTypes[0] == Context::class.java &&
                        JavaList::class.java.isAssignableFrom(it.returnType)
                }
                val match = candidates.firstOrNull { java.lang.reflect.Modifier.isPublic(it.modifiers) }
                    ?: candidates.firstOrNull()
                if (match != null) {
                    match.isAccessible = true
                    return match
                }
                current = current.superclass
            }
            return null
        }

        internal fun resolveProcessorInfoFromResult(buildResult: List<*>): SettingProcessorInfo? {
            val candidates = LinkedHashSet<Class<*>>()
            fun addHierarchy(cls: Class<*>) {
                var c: Class<*>? = cls
                while (c != null && c != Any::class.java) {
                    candidates.add(c)
                    c = c.superclass
                }
            }
            buildResult.filterNotNull().forEach { group ->
                var current: Class<*>? = group.javaClass
                while (current != null && current != Any::class.java) {
                    current.declaredFields.forEach { field ->
                        if (java.lang.reflect.Modifier.isStatic(field.modifiers)) return@forEach
                        field.isAccessible = true
                        when (val value = runCatching { field.get(group) }.getOrNull()) {
                            is Array<*> -> value.forEach { elem -> elem?.javaClass?.let(::addHierarchy) }
                            is Collection<*> -> value.forEach { elem -> elem?.javaClass?.let(::addHierarchy) }
                        }
                    }
                    current = current.superclass
                }
            }
            return candidates.firstNotNullOfOrNull(::buildSettingProcessorInfo)
        }

        internal fun buildSettingProcessorInfo(processorClass: Class<*>): SettingProcessorInfo? {
            if (java.lang.reflect.Modifier.isAbstract(processorClass.modifiers) || processorClass.isInterface) {
                return null
            }
            val ctor = processorClass.declaredConstructors.firstOrNull { c ->
                val t = c.parameterTypes
                t.size in 4..5 &&
                    t[0] == Context::class.java &&
                    t[1] == Int::class.javaPrimitiveType &&
                    t[2] == CharSequence::class.java &&
                    t[3] == Int::class.javaPrimitiveType &&
                    (t.size == 4 || t[4] == String::class.java)
            } ?: processorClass.declaredConstructors.firstOrNull { c ->
                isDefaultArgsProcessorConstructor(c.parameterTypes)
            } ?: return null

            var onClick: java.lang.reflect.Method? = null
            var current: Class<*>? = processorClass
            while (current != null && current != Any::class.java && onClick == null) {
                onClick = current.declaredMethods
                    .filter {
                        !it.isSynthetic && !it.isBridge &&
                            it.returnType == Void.TYPE &&
                            it.parameterTypes.size == 1 &&
                            it.parameterTypes[0].name == "kotlin.jvm.functions.Function0"
                    }
                    .sortedBy { it.name }
                    .firstOrNull()
                current = current.superclass
            }
            onClick ?: return null
            ctor.isAccessible = true
            onClick.isAccessible = true
            return SettingProcessorInfo(processorClass, ctor, onClick)
        }

        private fun isDefaultArgsProcessorConstructor(params: Array<Class<*>>): Boolean {
            return params.size >= 6 &&
                params[0] == Context::class.java &&
                params[1] == Int::class.javaPrimitiveType &&
                params[2] == CharSequence::class.java &&
                params[3] == Int::class.javaPrimitiveType &&
                params[params.size - 2] == Int::class.javaPrimitiveType &&
                params[params.size - 1].name == DEFAULT_CONSTRUCTOR_MARKER
        }
    }
}
