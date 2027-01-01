package com.yuwen.app.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf

data class Route(val name: String, val arg: String = "")

object Nav {
    val stack = mutableStateListOf(Route("tab_roles"))
    /** 0 = 底栏同级切换，+1 = 前进推入子页，-1 = 返回弹出 */
    var direction by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    val current: Route get() = stack.lastOrNull() ?: Route("tab_roles")

    fun go(name: String, arg: String = "") {
        val r = Route(name, arg)
        if (stack.lastOrNull() == r) return
        direction = 1
        stack.add(r)
    }

    fun tab(name: String) {
        val idx = stack.indexOfLast { it.name.startsWith("tab_") }
        direction = 0
        if (idx >= 0) {
            while (stack.size > idx + 1) stack.removeAt(stack.lastIndex)
            if (stack.last().name != name) stack[stack.lastIndex] = Route(name)
        } else stack.add(Route(name))
    }

    fun back(): Boolean {
        if (stack.size > 1) {
            direction = -1
            stack.removeAt(stack.lastIndex)
            return true
        }
        return false
    }
}
