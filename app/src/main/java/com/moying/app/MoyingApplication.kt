package com.moying.app

import android.app.Application
import java.net.ProxySelector

/** 应用启动最早入口：注册全局动态代理分流器，确保所有 OkHttp / HttpURLConnection / Media3 连接统一受控。 */
class MoyingApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ProxySelector.setDefault(MoyingProxySelector)
        ProxyAcceleratorManager.get(this).restoreIfEnabled()
    }
}
