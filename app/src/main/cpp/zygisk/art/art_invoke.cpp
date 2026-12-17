#include "zygisk/art/art_hook.h"
#include "zygisk/art/art_runtime.h"
#include <cstdint>
#include <vector>
#include "zygisk/logging/log.h"

namespace xa::zygisk {
namespace art_detail {
namespace {

bool load_box(JNIEnv *env, const char *cls_name, const char *value_of_sig,
              const char *unbox_name, const char *unbox_sig, PrimitiveBox *out) {
    jclass local = env->FindClass(cls_name);
    if (local == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        if (local != nullptr) env->DeleteLocalRef(local);
        return false;
    }
    jmethodID value_of = env->GetStaticMethodID(local, "valueOf", value_of_sig);
    jmethodID unbox = env->GetMethodID(local, unbox_name, unbox_sig);
    if (value_of == nullptr || unbox == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(local);
        return false;
    }
    auto global = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (global == nullptr) {
        env->ExceptionClear();
        return false;
    }
    out->cls = global;
    out->value_of = value_of;
    out->unbox = unbox;
    return true;
}

void destroy_box_cache(JNIEnv *env, BoxCache *cache) {
    PrimitiveBox *items[] = {
        &cache->z, &cache->b, &cache->c, &cache->s,
        &cache->i, &cache->j, &cache->f, &cache->d,
    };
    for (PrimitiveBox *item : items) {
        if (item->cls != nullptr) {
            env->DeleteGlobalRef(item->cls);
            item->cls = nullptr;
        }
        item->value_of = nullptr;
        item->unbox = nullptr;
    }
}

}  // namespace

bool init_box_cache(JNIEnv *env, BoxCache *out) {
    if (env == nullptr || out == nullptr) return false;
    *out = {};
    const bool ok =
        load_box(env, "java/lang/Boolean", "(Z)Ljava/lang/Boolean;", "booleanValue", "()Z", &out->z) &&
        load_box(env, "java/lang/Byte", "(B)Ljava/lang/Byte;", "byteValue", "()B", &out->b) &&
        load_box(env, "java/lang/Character", "(C)Ljava/lang/Character;", "charValue", "()C", &out->c) &&
        load_box(env, "java/lang/Short", "(S)Ljava/lang/Short;", "shortValue", "()S", &out->s) &&
        load_box(env, "java/lang/Integer", "(I)Ljava/lang/Integer;", "intValue", "()I", &out->i) &&
        load_box(env, "java/lang/Long", "(J)Ljava/lang/Long;", "longValue", "()J", &out->j) &&
        load_box(env, "java/lang/Float", "(F)Ljava/lang/Float;", "floatValue", "()F", &out->f) &&
        load_box(env, "java/lang/Double", "(D)Ljava/lang/Double;", "doubleValue", "()D", &out->d);
    if (!ok) {
        destroy_box_cache(env, out);
    }
    return ok;
}

}  // namespace art_detail

using namespace art_detail;

jobject art_invoke_backup(JNIEnv *env, jmethodID mid, jclass target_cls,
                          jboolean is_static, jchar return_type, jstring param_types,
                          jobject this_object, jobjectArray args) {
    if (!art_hook_initialized() || env == nullptr || mid == nullptr || target_cls == nullptr) {
        return nullptr;
    }

    const jsize param_count = (param_types != nullptr) ? env->GetStringLength(param_types) : 0;
    constexpr jsize STACK_PARAM_CAP = 64;
    jchar stack_ptypes[STACK_PARAM_CAP]{};
    std::vector<jchar> heap_ptypes;
    jchar *ptypes = stack_ptypes;
    if (param_count > STACK_PARAM_CAP) {
        heap_ptypes.resize(static_cast<size_t>(param_count));
        ptypes = heap_ptypes.data();
    }
    if (param_count > 0) {
        env->GetStringRegion(param_types, 0, param_count, ptypes);
        if (env->ExceptionCheck()) return nullptr;
    }

    const jsize argc = (args != nullptr) ? env->GetArrayLength(args) : 0;
    if (argc < 0) return nullptr;

    constexpr jsize STACK_ARG_CAP = 8;
    jvalue stack_jargs[STACK_ARG_CAP]{};
    uint8_t stack_ref_flags[STACK_ARG_CAP]{};
    std::vector<jvalue> heap_jargs;
    std::vector<uint8_t> heap_ref_flags;
    jvalue *jargs = stack_jargs;
    uint8_t *jarg_refs = stack_ref_flags;
    if (argc > STACK_ARG_CAP) {
        heap_jargs.resize(static_cast<size_t>(argc));
        heap_ref_flags.assign(static_cast<size_t>(argc), 0);
        jargs = heap_jargs.data();
        jarg_refs = heap_ref_flags.data();
    }

    auto cleanup_refs = [&](jsize limit) {
        for (jsize idx = 0; idx < limit; ++idx) {
            if (jarg_refs[idx] != 0 && jargs[idx].l != nullptr) {
                env->DeleteLocalRef(jargs[idx].l);
                jargs[idx].l = nullptr;
                jarg_refs[idx] = 0;
            }
        }
    };

    const BoxCache &boxes = state().boxes;
    for (jsize i = 0; i < argc; ++i) {
        jobject arg = env->GetObjectArrayElement(args, i);
        if (env->ExceptionCheck()) {
            cleanup_refs(i);
            return nullptr;
        }
        if (i >= param_count) {
            jargs[i].l = arg;
            jarg_refs[i] = (arg != nullptr) ? 1 : 0;
            continue;
        }

        bool is_prim = true;
        switch (static_cast<char>(ptypes[i])) {
            case 'Z':
                jargs[i].z = (arg != nullptr) ? env->CallBooleanMethod(arg, boxes.z.unbox) : JNI_FALSE;
                break;
            case 'B':
                jargs[i].b = (arg != nullptr) ? env->CallByteMethod(arg, boxes.b.unbox) : 0;
                break;
            case 'C':
                jargs[i].c = (arg != nullptr) ? env->CallCharMethod(arg, boxes.c.unbox) : 0;
                break;
            case 'S':
                jargs[i].s = (arg != nullptr) ? env->CallShortMethod(arg, boxes.s.unbox) : 0;
                break;
            case 'I':
                jargs[i].i = (arg != nullptr) ? env->CallIntMethod(arg, boxes.i.unbox) : 0;
                break;
            case 'J':
                jargs[i].j = (arg != nullptr) ? env->CallLongMethod(arg, boxes.j.unbox) : 0;
                break;
            case 'F':
                jargs[i].f = (arg != nullptr) ? env->CallFloatMethod(arg, boxes.f.unbox) : 0.0f;
                break;
            case 'D':
                jargs[i].d = (arg != nullptr) ? env->CallDoubleMethod(arg, boxes.d.unbox) : 0.0;
                break;
            default:
                is_prim = false;
                jargs[i].l = arg;
                jarg_refs[i] = (arg != nullptr) ? 1 : 0;
                break;
        }
        if (is_prim) {
            if (arg != nullptr) env->DeleteLocalRef(arg);
            if (env->ExceptionCheck()) {
                cleanup_refs(i);
                return nullptr;
            }
        }
    }

    // CallStatic* / CallNonvirtual* require target_cls (original declaring class),
    // paired with the pre-captured backup_id from the generated DexMaker class.
    jobject result = nullptr;
    if (is_static == JNI_TRUE) {
        switch (static_cast<char>(return_type)) {
            case 'V':
                env->CallStaticVoidMethodA(target_cls, mid, jargs);
                break;
            case 'Z': {
                jboolean v = env->CallStaticBooleanMethodA(target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.z.cls, boxes.z.value_of, v);
                break;
            }
            case 'B': {
                jbyte v = env->CallStaticByteMethodA(target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.b.cls, boxes.b.value_of, v);
                break;
            }
            case 'C': {
                jchar v = env->CallStaticCharMethodA(target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.c.cls, boxes.c.value_of, v);
                break;
            }
            case 'S': {
                jshort v = env->CallStaticShortMethodA(target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.s.cls, boxes.s.value_of, v);
                break;
            }
            case 'I': {
                jint v = env->CallStaticIntMethodA(target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.i.cls, boxes.i.value_of, v);
                break;
            }
            case 'J': {
                jlong v = env->CallStaticLongMethodA(target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.j.cls, boxes.j.value_of, v);
                break;
            }
            case 'F': {
                jfloat v = env->CallStaticFloatMethodA(target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.f.cls, boxes.f.value_of, v);
                break;
            }
            case 'D': {
                jdouble v = env->CallStaticDoubleMethodA(target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.d.cls, boxes.d.value_of, v);
                break;
            }
            default:
                result = env->CallStaticObjectMethodA(target_cls, mid, jargs);
                break;
        }
    } else {
        switch (static_cast<char>(return_type)) {
            case 'V':
                env->CallNonvirtualVoidMethodA(this_object, target_cls, mid, jargs);
                break;
            case 'Z': {
                jboolean v = env->CallNonvirtualBooleanMethodA(this_object, target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.z.cls, boxes.z.value_of, v);
                break;
            }
            case 'B': {
                jbyte v = env->CallNonvirtualByteMethodA(this_object, target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.b.cls, boxes.b.value_of, v);
                break;
            }
            case 'C': {
                jchar v = env->CallNonvirtualCharMethodA(this_object, target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.c.cls, boxes.c.value_of, v);
                break;
            }
            case 'S': {
                jshort v = env->CallNonvirtualShortMethodA(this_object, target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.s.cls, boxes.s.value_of, v);
                break;
            }
            case 'I': {
                jint v = env->CallNonvirtualIntMethodA(this_object, target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.i.cls, boxes.i.value_of, v);
                break;
            }
            case 'J': {
                jlong v = env->CallNonvirtualLongMethodA(this_object, target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.j.cls, boxes.j.value_of, v);
                break;
            }
            case 'F': {
                jfloat v = env->CallNonvirtualFloatMethodA(this_object, target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.f.cls, boxes.f.value_of, v);
                break;
            }
            case 'D': {
                jdouble v = env->CallNonvirtualDoubleMethodA(this_object, target_cls, mid, jargs);
                if (!env->ExceptionCheck()) result = env->CallStaticObjectMethod(boxes.d.cls, boxes.d.value_of, v);
                break;
            }
            default:
                result = env->CallNonvirtualObjectMethodA(this_object, target_cls, mid, jargs);
                break;
        }
    }

    cleanup_refs(argc);
    return result;
}
}  // namespace xa::zygisk
