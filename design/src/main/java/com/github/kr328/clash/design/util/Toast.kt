package com.github.kr328.clash.design.util

import com.github.kr328.clash.design.Design
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.ui.ToastDuration
import com.google.android.material.dialog.MaterialAlertDialogBuilder

fun localizeError(raw: String?): String {
    val m = (raw ?: "").trim()
    if (m.isEmpty() || m.equals("Unknown", true)) return "未知错误，请重试"
    val low = m.lowercase()
    val zh = when {
        "connection closed" in low -> "连接已断开，请换个节点或重新连接"
        "connection reset" in low -> "连接被重置，请换个节点重试"
        "connection refused" in low -> "连接被拒绝，节点可能不可用"
        "timed out" in low || "timeout" in low -> "连接超时，请检查网络或换个节点"
        "unknown host" in low || "unable to resolve host" in low -> "无法解析地址，请检查网络"
        "network is unreachable" in low -> "网络不可达，请检查网络连接"
        "ssl" in low || "certificate" in low -> "安全连接失败，证书可能有问题"
        "401" in low || "unauthorized" in low -> "登录已失效或账号密码不对"
        "403" in low || "forbidden" in low -> "被服务器拒绝访问"
        "404" in low || "not found" in low -> "找不到订阅地址，链接可能已失效"
        "500" in low || "502" in low || "503" in low -> "服务器暂时出错，请稍后重试"
        "invalid url" in low -> "订阅链接格式不对"
        "permission denied" in low -> "权限不足，请检查应用权限"
        else -> return m
    }
    return zh
}

suspend fun Design<*>.showExceptionToast(message: CharSequence) {
    val text = localizeError(message.toString())
    showToast(text, ToastDuration.Long) {
        setAction(R.string.detail) {
            MaterialAlertDialogBuilder(it.context)
                .setTitle(R.string.error)
                .setMessage(text + "\n\n" + message)
                .setCancelable(true)
                .setPositiveButton(R.string.ok) { _, _ -> }
                .show()
        }
    }
}

suspend fun Design<*>.showExceptionToast(exception: Exception) {
    showExceptionToast(exception.message ?: "未知错误，请重试")
}
