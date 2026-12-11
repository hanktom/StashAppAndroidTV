package com.github.damontecres.stashapp.util

/**
 * Turn an exception from deleting a scene into a short user-facing message.
 *
 * Deleting with delete_file=true fails on the server when the file's storage isn't mounted,
 * so call that case out.
 */
fun describeDeleteError(ex: Throwable): String {
    val raw =
        generateSequence(ex) { it.cause }
            .mapNotNull { it.message }
            .joinToString("\n")
    val lower = raw.lowercase()
    val notMounted =
        listOf(
            "no such file",
            "not exist",
            "cannot find",
            "not mounted",
            "permission denied",
            "read-only file system",
            "input/output error",
            "transport endpoint is not connected",
            "stale file handle",
        ).any { it in lower }
    return if (notMounted) {
        "檔案所在的儲存裝置可能沒有掛載或無法存取，請確認硬碟或網路磁碟已連線後再試。\n\n伺服器訊息：${raw.take(300)}"
    } else if (raw.isNotBlank()) {
        "伺服器回報錯誤：${raw.take(300)}"
    } else {
        "發生未知錯誤（${ex::class.simpleName}）"
    }
}
