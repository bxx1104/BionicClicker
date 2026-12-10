package com.liuxi.bionicclicker

/** 一个点击点位（物理像素坐标）。纯数据类，不依赖 Android，便于单元测试。 */
data class ClickPoint(
    var x: Int,
    var y: Int,
    var enabled: Boolean = true
)