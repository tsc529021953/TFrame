package com.sc.tmp_cw.app

import android.content.Context
import android.util.DisplayMetrics
import android.view.WindowManager
import com.sc.tmp_cw.di.DaggerAppComponent
import com.sc.tmp_cw.service.TmpServiceDelegate
import com.nbhope.lib_frame.app.HopeBaseApp
import com.nbhope.lib_frame.di.DaggerBaseAppComponent
import com.nbhope.lib_frame.utils.DeviceUtil
import me.jessyan.autosize.AutoSizeConfig
import timber.log.Timber

/**
 * @author  tsc
 * @date  2022/7/27 17:06
 * @version 0.0.0-1
 * @description
 */
class AppHope : HopeBaseApp() {
    override fun onCreate() {
//        if (DeviceUtil.isMainProcess(this)) {
            correctAutoSizeScreenSize()
            super.onCreate()
//            initTimber()
            println("on app onCreate")
            Timber.i("初始化 准备开启服务！${DeviceUtil.getPlayerVersionCode(this)}")
            TmpServiceDelegate.getInstance()?.init(this)
//        }
    }

    /**
     * AndroidAutoSize 的屏幕尺寸在 InitProvider(进程创建时)只读一次并缓存,
     * 之后仅靠 onConfigurationChanged 刷新。MainActivity 是 HOME 应用、开机自启,
     * 进程起来时车机显示参数可能未就绪,缓存到偏小的屏宽会让 density 按比例算小,
     * 表现为整个界面 dp 尺寸缩水(横向列表一行 5 个变 10 个、图片变半大)。
     * 在 Application 启动时用窗口管理器实测值校正缓存。
     * 注意:若显示就绪晚于本方法,需配合 onConfigurationChanged 自动刷新缓存
     * (库已注册 ComponentCallbacks),必要时可在 MainActivity 重写 getResources()
     * 持续重适配,见 AutoSizeCompat.autoConvertDensityOfGlobal。
     */
    private fun correctAutoSizeScreenSize() {
        try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getMetrics(dm)
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                val config = AutoSizeConfig.getInstance()
                Timber.i("AutoSize screen correct: ${config.screenWidth}x${config.screenHeight} -> ${dm.widthPixels}x${dm.heightPixels}")
                config.setScreenWidth(dm.widthPixels)
                config.setScreenHeight(dm.heightPixels)
            } else {
                Timber.w("AutoSize screen correct skip: invalid metrics ${dm.widthPixels}x${dm.heightPixels}")
            }
        } catch (e: Exception) {
            Timber.e(e, "AutoSize screen size correct fail")
        }
    }

    private fun initTimber() {
//        if (!BuildConfig.DEBUG) {
//            // 保存日志在sdcard/Android/data/com.nbhope.tframe/cache 中
//            Timber.plant(FileLoggingTree())
////            Timber.plant(ThreadAwareDebugTree())
//        } else {
//            Timber.plant(ThreadAwareDebugTree())
//        }
    }

    override fun inject() {
        super.inject()
        val component = DaggerAppComponent.builder().appComponent(getAppComponent()).build()
        Timber.d("$packageName $component")
        component.inject(this)
        getInjectors()[packageName] = component.androidInjector
    }
}
