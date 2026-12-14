//! JNI 边界：只暴露原语与字符串，避免跨语言对象编组。
//! Kotlin 侧类名 `com.liuxi.bionicclicker.NativeCoreKt`（文件级 external 函数 → 静态方法）。

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Mutex;

use jni::objects::{JClass, JDoubleArray, JString};
use jni::sys::{jboolean, jint, jlong};
use jni::JNIEnv;

use crate::core::{Core, STATUS_FINISHED};

static CORE: Mutex<Option<Core>> = Mutex::new(None);

fn with_core<R>(f: impl FnOnce(&mut Core) -> R, fallback: R) -> R {
    let mut guard = match CORE.lock() {
        Ok(g) => g,
        Err(poisoned) => poisoned.into_inner(),
    };
    let core = guard.get_or_insert_with(Core::new);
    match catch_unwind(AssertUnwindSafe(|| f(core))) {
        Ok(v) => v,
        Err(_) => fallback,
    }
}

fn read_string(env: &mut JNIEnv, s: &JString) -> String {
    match env.get_string(s) {
        Ok(js) => js.to_str().map(|v| v.to_owned()).unwrap_or_default(),
        Err(_) => String::new(),
    }
}

fn write_string(env: &mut JNIEnv, s: &str) -> jni::sys::jstring {
    match env.new_string(s) {
        Ok(v) => v.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeCreate(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    with_core(|_c| 1i64, 0)
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeLoad(
    mut env: JNIEnv,
    _class: JClass,
    _handle: jlong,
    blob: JString,
) {
    let blob = read_string(&mut env, &blob);
    with_core(|c| c.load(&blob), ());
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeSave(
    mut env: JNIEnv,
    _class: JClass,
    _handle: jlong,
) -> jni::sys::jstring {
    let blob = with_core(|c| c.save(), String::new());
    write_string(&mut env, &blob)
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeSetInt(
    mut env: JNIEnv,
    _class: JClass,
    _handle: jlong,
    key: JString,
    value: jint,
) {
    let key = read_string(&mut env, &key);
    with_core(|c| c.cfg.set_int(&key, value), ());
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeGetInt(
    mut env: JNIEnv,
    _class: JClass,
    _handle: jlong,
    key: JString,
    def: jint,
) -> jint {
    let key = read_string(&mut env, &key);
    with_core(|c| c.cfg.get_int(&key, def), def)
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativePoints(
    mut env: JNIEnv,
    _class: JClass,
    _handle: jlong,
) -> jni::sys::jstring {
    let s = with_core(
        |c| {
            c.cfg
                .points
                .iter()
                .map(|p| format!("{},{},{}", p.x, p.y, if p.enabled { 1 } else { 0 }))
                .collect::<Vec<_>>()
                .join("|")
        },
        String::new(),
    );
    write_string(&mut env, &s)
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeSetPoints(
    mut env: JNIEnv,
    _class: JClass,
    _handle: jlong,
    blob: JString,
) {
    let blob = read_string(&mut env, &blob);
    with_core(
        |c| {
            c.cfg.points = crate::core::Config::from_blob(&format!("points={blob}")).points;
        },
        (),
    );
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeStartTask(
    _env: JNIEnv,
    _class: JClass,
    _handle: jlong,
    engine_seed: jlong,
    slow_seed: jlong,
) -> jboolean {
    let ok = with_core(|c| c.start_task(engine_seed, slow_seed), false);
    if ok {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeNextStep(
    env: JNIEnv,
    _class: JClass,
    _handle: jlong,
    out: JDoubleArray,
) -> jint {
    let mut buf = [0f64; 6];
    let status = with_core(|c| c.next_step(&mut buf), STATUS_FINISHED);
    if status == crate::core::STATUS_OK && env.set_double_array_region(&out, 0, &buf).is_err() {
        return STATUS_FINISHED;
    }
    status
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeStopTask(
    _env: JNIEnv,
    _class: JClass,
    _handle: jlong,
) {
    with_core(|c| c.stop_task(), ());
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeClickCount(
    _env: JNIEnv,
    _class: JClass,
    _handle: jlong,
) -> jint {
    with_core(|c| c.click_count() as jint, 0)
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeIsRunning(
    _env: JNIEnv,
    _class: JClass,
    _handle: jlong,
) -> jboolean {
    if with_core(|c| c.is_running(), false) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_liuxi_bionicclicker_NativeCoreKt_nativeVersion(
    mut env: JNIEnv,
    _class: JClass,
) -> jni::sys::jstring {
    write_string(&mut env, &format!("bionic-core {}", env!("CARGO_PKG_VERSION")))
}
