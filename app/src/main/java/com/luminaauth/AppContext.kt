package com.luminaauth

import android.content.Context

object AppContext {
    private var context: Context? = null

    @JvmStatic
    fun init(ctx: Context) {
        context = ctx.applicationContext
    }

    /**
     * 轻量挂接 Context。
     * 后台服务可能在从未打开过界面时自启，此时 [context] 仍为 null，
     * 登录链路调用 [get] 会空指针；服务 onCreate 先调本方法兜底。
     */
    @JvmStatic
    fun attach(ctx: Context) {
        if (context == null) context = ctx.applicationContext
    }

    @JvmStatic
    fun get(): Context = context!!
}
