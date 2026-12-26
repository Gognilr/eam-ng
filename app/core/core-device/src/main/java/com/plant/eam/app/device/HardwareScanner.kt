package com.plant.eam.app.device

/** Q-011 待厂商样机。每次订阅仅属于一个前台扫码页面，关闭时解除监听。 */
fun interface HardwareScanner {
    fun start(onPayload: (String) -> Unit): AutoCloseable
}
