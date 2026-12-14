package com.liuxi.bionicclicker

/**
 * Rust 内核（libbionic_core.so）的 JNI 声明。
 * 文件级 external 函数编译为静态 native 方法，类名 NativeCoreKt，与 Rust 侧符号一一对应。
 */
external fun nativeCreate(): Long
external fun nativeLoad(handle: Long, blob: String)
external fun nativeSave(handle: Long): String
external fun nativeSetInt(handle: Long, key: String, value: Int)
external fun nativeGetInt(handle: Long, key: String, defaultValue: Int): Int
external fun nativePoints(handle: Long): String
external fun nativeSetPoints(handle: Long, blob: String)
external fun nativeStartTask(handle: Long, engineSeed: Long, slowSeed: Long): Boolean
external fun nativeNextStep(handle: Long, out: DoubleArray): Int
external fun nativeStopTask(handle: Long)
external fun nativeClickCount(handle: Long): Int
external fun nativeIsRunning(handle: Long): Boolean
external fun nativeVersion(): String
