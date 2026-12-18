package com.liuxi.bionicclicker

/**
 * 点击通道：把「经 Rust 内核算好的一次点击（坐标、按压时长）」真正发到系统。
 * 点击的随机逻辑完全不在这里，这里只负责注入方式（无障碍手势 / Root su）。
 */
interface ClickChannel {
    /** 同步执行一次点击并返回是否成功；耗时会计入节拍补偿。 */
    fun click(x: Float, y: Float, pressMs: Long): Boolean

    fun close() {}
}