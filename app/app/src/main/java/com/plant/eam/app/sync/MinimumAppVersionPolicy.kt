package com.plant.eam.app.sync

class MinimumAppVersionException(
    val requiredVersion: String,
) : IllegalStateException("当前 App 版本低于服务端最低要求")

object MinimumAppVersionPolicy {
    fun requireSupported(
        currentVersion: String,
        minimumVersion: String,
    ) {
        val current = parse(currentVersion)
        val minimum = parse(minimumVersion)
        if (compare(current, minimum) < 0) throw MinimumAppVersionException(minimumVersion)
    }

    private fun parse(value: String): List<Int> {
        require(value.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) { "App 版本必须是三段非负整数" }
        return value.split('.').map { segment ->
            segment.toIntOrNull() ?: throw IllegalArgumentException("App 版本段超出整数范围")
        }
    }

    private fun compare(
        left: List<Int>,
        right: List<Int>,
    ): Int = left.indices.firstNotNullOfOrNull { index -> left[index].compareTo(right[index]).takeIf { it != 0 } } ?: 0
}
