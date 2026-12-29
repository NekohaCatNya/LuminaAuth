package com.luminaauth

import android.content.Context
import com.liulishuo.filedownloader.FileDownloader
import com.liulishuo.filedownloader.services.DownloadMgrInitialParams

object AppContext {
    private var context: Context? = null

    /** 下载器只在真正下载更新时才初始化，常驻服务进程不再背着一堆常驻下载线程。 */
    @Volatile
    private var downloaderReady = false

    @JvmStatic
    fun init(ctx: Context) {
        context = ctx.applicationContext
    }

    @JvmStatic
    fun ensureDownloader(ctx: Context) {
        if (downloaderReady) return
        synchronized(this) {
            if (downloaderReady) return
            FileDownloader.init(
                ctx.applicationContext,
                DownloadMgrInitialParams.InitCustomMaker()
                    .maxNetworkThreadCount(4)
                    .connectionCountAdapter { _, _, _, _ -> 4 }
            )
            downloaderReady = true
        }
    }

    /**
     * 轻量挂接 Context（不初始化 FileDownloader）。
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
