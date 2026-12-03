package com.sc.tmp_cw

import android.Manifest
import android.animation.ObjectAnimator
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Looper
import android.content.res.Resources
import android.provider.Settings
import android.view.Gravity
import android.view.View
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import com.alibaba.android.arouter.launcher.ARouter
import com.nbhope.lib_frame.base.BaseBindingActivity
import com.nbhope.lib_frame.event.RemoteMessageEvent
import com.nbhope.lib_frame.network.NetworkCallback
import com.nbhope.lib_frame.utils.HopeUtils
import com.nbhope.lib_frame.utils.LiveEBUtil
import com.nbhope.lib_frame.utils.TimerHandler
import com.nbhope.phfame.utils.VoiceUtil
import com.sc.tmp_cw.constant.MessageConstant
import com.sc.tmp_cw.databinding.ActivityMainBinding
import com.sc.tmp_cw.inter.IMainView
import com.sc.tmp_cw.service.TmpServiceDelegate
import com.sc.tmp_cw.service.TmpServiceImpl
import com.sc.tmp_cw.utils.FlavorConfigUtil
import com.sc.tmp_cw.vm.MainViewModel
import com.sc.tmp_cw.weight.KeepStateNavigator
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.jessyan.autosize.AutoSizeCompat
import me.jessyan.autosize.AutoSizeConfig
import timber.log.Timber
import javax.inject.Inject


/**
 * @author  tsc
 * @date  2024/4/25 17:47
 * @version 0.0.0-1
 * @description
1. 标题栏 背景 渐变色
1）欢迎词 文字+背景  （显隐）
2）时间信息 （从协议解析，x±50px）
3）站点信息 运行停靠到站信息（从PIS接口协议解析） （每过10秒在x,y±50px内随机更新位置；
进站触发闪烁，离站触发停止闪烁）
4）
2.互动查询区域 （开机默认播放PIS流媒体；
若连不上组播IP，则默认播放本地指定路径首个视频（宣传片）；
激活互动则中止播放；
点击退出互动则恢复播放）

3.播放区域
4.快捷按钮区域 隐藏在右侧，有显隐动画
1）退出互动接收组播
2）锁定解锁【密码】
3）资源管理【密码】
4）系统设置【密码】
5）观景模式
0.0.0-2
 1）自动设置为主程序
 2）列车开进来的动画
 */
class MainActivity : BaseBindingActivity<ActivityMainBinding, MainViewModel>(), IMainView {

    companion object {

        const val TAG_LIST = "TAG_LIST"
        const val TAG_HOME = "TAG_HOME"
        const val TAG_BACK = "TAG_BACK"

        /** 挂在MainActivity FM上的密码弹窗tag(InteractiveGuideFragment弹出,
         *  自动回主页时需按此tag关掉,防止弹窗残留到主页) */
        const val TAG_PASSWORD_DIALOG = "personalTipDialog"

        const val REQUEST_CODE = 10085

        var PERMISSIONS = arrayListOf(
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
                Manifest.permission.READ_EXTERNAL_STORAGE,
        )

        const val PLAY_IMAGE_TIME = 15000L
        const val CTRL_LAYOUT_VIEW_TIME = 10000L

        var iMain: IMainView? = null

    }

    override var layoutId: Int = R.layout.activity_main

    @Inject
    override lateinit var viewModel: MainViewModel

    @Inject
    lateinit var networkCallback: NetworkCallback

    /**
     * AndroidAutoSize 自动模式只在 Activity 创建时适配一次;MainActivity 是常驻
     * singleTask 宿主,车机冷启动时显示参数就绪晚于进程启动的话,错误的 density
     * 不会再被刷新(所有互动页 fragment 都在本页内,不会触发重建)。
     * 这里按屏幕缓存变化重新适配:缓存与上次适配时一致就直接跳过,
     * 每次都重跑会在布局中途翻转 density(部分 view 新旧密度混测导致错位),
     * 且 getResources 调用频率极高,重复适配是纯开销。
     * 注意:autoConvertDensity 要求主线程,需挡掉子线程的 getResources() 调用。
     */
    private var lastAdaptScreenWidth = 0
    private var lastAdaptScreenHeight = 0

    override fun getResources(): Resources {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val config = AutoSizeConfig.getInstance()
            // 首次调用(0,0)必然不等,天然覆盖启动时的第一次适配
            if (config.screenWidth != lastAdaptScreenWidth || config.screenHeight != lastAdaptScreenHeight) {
                lastAdaptScreenWidth = config.screenWidth
                lastAdaptScreenHeight = config.screenHeight
                try {
                    AutoSizeCompat.autoConvertDensityOfGlobal(super.getResources())
                } catch (e: Exception) {
                    // 失败则复位标记,下次getResources仍会重试,与原逐次调用语义一致
                    lastAdaptScreenWidth = 0
                    lastAdaptScreenHeight = 0
                    Timber.e(e, "autoConvertDensityOfGlobal fail")
                }
            }
        }
        return super.getResources()
    }

    private lateinit var mNavHostFragment: NavHostFragment

    private var currLayout: View? = null

    private lateinit var navController: NavController

    var iconAnimator: ObjectAnimator? = null

    /**
     * 左侧上方图标动画
     */
    var timerHandler: TimerHandler? = null

    var drawLayoutTimerHandler: TimerHandler? = null

    /**
     * 后台期间收到的回主页请求标记。
     * 详情页/到站播报盖住本Activity时(onSaveInstanceState已执行),FragmentManager拒绝
     * commitNow,导航必然抛异常;置true等onResume补执行,避免回主页与按钮恢复双双丢失
     */
    private var pendingHome = false

    private var listener = androidx.lifecycle.Observer<Any> {
        it as RemoteMessageEvent
        when (it.cmd) {
            MessageConstant.SERVICE_INIT_SUCCESS -> {
                if (TmpServiceDelegate.service() != null)
                    binding.service = TmpServiceDelegate.service()!!
                Timber.i("SERVICE_INIT_SUCCESS ${TmpServiceDelegate.service()}")

//                TmpServiceDelegate.service()?.test("")
            }
            MessageConstant.CMD_BACK_HOME -> {
                homeDelay()
            }
            MessageConstant.CMD_STATION_NOTIFY_END -> {
                showHideTitle(true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        iMain = this
        super.onCreate(savedInstanceState)
        hideSystemUI()
        System.out.println("onCreate ??? $requestedOrientation ${requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE}")
        if (requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        binding.rightLy.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        binding.rightLy.setScrimColor(Color.TRANSPARENT)
        if (TmpServiceImpl.isFirstInitVoice) {
            TmpServiceImpl.isFirstInitVoice = false
//            Timber.i("voice2 ${viewModel.spManager.getInt(MessageConstant.SP_PARAM_DEFAULT_VOICE_OPEN, 1)}")
            if (viewModel.spManager.getInt(MessageConstant.SP_PARAM_DEFAULT_VOICE_OPEN, 1) == 1) {
                val voice = viewModel.spManager.getInt(MessageConstant.SP_PARAM_VOICE, 0)
                Timber.i("set default voice $voice")
                if (voice != VoiceUtil.getVolume(this))
                    VoiceUtil.setVolume(this, voice)
            } else
                VoiceUtil.setScience(this)
        }
        showHideTitle(false)
    }

    override fun onResume() {
        super.onResume()
        // 优化：只在必要时检查速度，避免频繁反射调用
        checkSpeed()
        timerHandler?.start()
        TmpServiceDelegate.service()?.hideFloat(0)
        // 补执行后台期间挂起的回主页请求(来源见home()注释)
        if (pendingHome) {
            Timber.i("onResume: 执行延迟的回主页请求")
            doHome()
        }
    }

    override fun subscribeUi() {
        if (TmpServiceDelegate.service() != null) {
            binding.service = TmpServiceDelegate.service()!!

//            TmpServiceDelegate.service()!!.stationObs.set("大数据法拉克司法局阿里上飞机啊生发剂拉萨")
//            binding.titleLy2.stationTv.startMarquee()
//            val marqueeFactory: SimpleMF<String?> = SimpleMF<String?>(this)
//            marqueeFactory.setData(datas)
//            binding.titleLy2.stationTv.setMarqueeFactory(marqueeFactory)
//            binding.titleLy2.stationTv.startFlipping()
            // 站点文本更新走databinding:activity_main的include已传app:service,
            // module_title_info内绑定@{service.stationObs}自动刷新;
            // 不再手工addOnPropertyChangedCallback——那会强持已销毁Activity且
            // onDestroy不移除,Activity重建一次就泄漏一整棵View树
        }
        binding.vm = viewModel
        initParam()
        if (checkPermissions(true)) {
            init()
        }

        /*初始导航*/
        mNavHostFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        // setup custom navigator
        val navigator = KeepStateNavigator(this, mNavHostFragment.childFragmentManager, R.id.nav_host_fragment)
        navController = mNavHostFragment.navController
        navController.navigatorProvider.addNavigator(navigator)
        navController.setGraph(R.navigation.home_navigation)
//        layoutClick(binding.rtspBtn)


        binding.listBtn.setOnClickListener {
            binding.rightLy.openDrawer(Gravity.RIGHT)
        }
        binding.homeBtn.setOnClickListener {
            home()
        }

//        binding.rtspBtn.setOnClickListener {
//            layoutClick(binding.rtspBtn) {
//                navController.navigate(R.id.navigation_stream_media, null)
//            }
//        }
//        binding.localBtn.setOnClickListener {
//            layoutClick(binding.localBtn) {
//                navController.navigate(R.id.navigation_local, null)
//            }
//        }
        binding.fjBtn.setOnClickListener {
            layoutClick(binding.jhBtn, true) {
                ARouter.getInstance().build(MessageConstant.ROUTH_SCENERY).navigation(this)
            }
        }
        binding.jhBtn.setOnClickListener {
//            TmpServiceDelegate.service()?.test("")
            layoutClick(binding.jhBtn, true) {
                navController.navigate(R.id.navigation_interactive, null)
                // navigate内部commitNow同步执行,返回时各fragment的onHiddenChanged已派发完毕,
                // 此处显式重申最终按钮状态,保证进入互动页后home键可见、list键隐藏
                show(arrayListOf(TAG_HOME))
                if (FlavorConfigUtil.isFlavorB())  binding.titleLy2.logoLy.visibility = View.GONE
            }
        }
//        ARouter.getInstance().build(MessageConstant.ROUTH_PARAM).navigation(this)

        /*自动收起侧边栏*/
        binding.rightLy.addDrawerListener(object : DrawerLayout.DrawerListener {
            override fun onDrawerSlide(p0: View, p1: Float) {

            }

            override fun onDrawerOpened(p0: View) {
                if (drawLayoutTimerHandler == null) {
                    drawLayoutTimerHandler = TimerHandler(MessageConstant.MAIN_DRAW_LAYOUT_TIME) {
                        this@MainActivity.runOnUiThread {
                            try {
                                binding.rightLy.closeDrawer(Gravity.RIGHT)
                            } catch (e: Exception) {}
                        }
                    }
                }
                drawLayoutTimerHandler?.start()
            }

            override fun onDrawerClosed(p0: View) {
                drawLayoutTimerHandler?.stop()
            }

            override fun onDrawerStateChanged(p0: Int) {

            }
        })
        binding.rightDl.setOnTouchListener { view, motionEvent ->
            drawLayoutTimerHandler?.start()
            return@setOnTouchListener false
        }
    }

    fun initParam() {
        val finishTime = viewModel.spManager.getLong(MessageConstant.SP_FINISH_TIME, MessageConstant.FINISH_TIME)
        if (finishTime != MessageConstant.FINISH_TIME)
            MessageConstant.FINISH_TIME = finishTime
    }

    private fun checkSpeed() {
        val speed = viewModel.spManager.getFloat(MessageConstant.SP_MARQUEE_SPEED, 3f)
        // 优化：只在速度变化时才调用 setMarqueeSpeed
        if (speed != viewModel.speedObs.get()) {
            viewModel.speedObs.set(speed)

            Timber.i("设置跑马灯速度: $speed")
            binding.titleLy2.stationTv.setMarqueeSpeed(speed * 10)
        }
//        if (speed.toInt()  != binding.titleLy2.stationTv.getSpeed()) {
//            Timber.i("设置跑马灯速度: $speed")
////            binding.titleLy2.stationTv.setMarqueeSpeed(speed)
//            binding.titleLy2.stationTv.setSpeed(speed.toInt() )
//        }
    }

    private fun layoutClick(view: View, hideDL: Boolean = false, callback: (() -> Unit)? = null) {
        if (currLayout == view) return

        if (hideDL) {
            binding.rightLy.closeDrawer(Gravity.RIGHT)
        }
        callback?.invoke()
//        if (currLayout != null) {
//            currLayout!!.isSelected = false
//            currLayout!!.scaleX = 1f
//            currLayout!!.scaleY = 1f
//        }
////        if (currLayout is TextView)
////            (currLayout as TextView).textSize = DisplayUtil.px2sp(this, resources.getDimension(R.dimen.home_text_tab_size)).toFloat()
//        view.isSelected = true
//        currLayout = view
//        currLayout!!.scaleX = 1.2f
//        currLayout!!.scaleY = 1.2f
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE && checkPermissions(false)) {
            System.out.println("onRequestPermissionsResult ")
            init()
        }
    }

    override fun initData() {
        LiveEBUtil.regist(RemoteMessageEvent::class.java, this, listener)
    }

    override fun linkViewModel() {

    }

    override fun onDestroy() {
        super.onDestroy()
        LiveEBUtil.unRegist(RemoteMessageEvent::class.java, listener)
        // 静态引用置空,避免持有已销毁Activity造成泄漏
        iMain = null
        iconAnimator?.cancel()
        iconAnimator?.removeAllListeners()
        // 释放硬件图层资源
        binding.titleLy2.logoLy.setLayerType(View.LAYER_TYPE_NONE, null)
        timerHandler?.stop()
        drawLayoutTimerHandler?.stop()
    }

    private fun init() {
        //
        if (!FlavorConfigUtil.isFlavorB()) {
            // 优化动画性能：使用 translationY 替代 alpha，避免表层重建
            iconAnimator = ObjectAnimator.ofFloat(binding.titleLy2.logoLy, "translationY", 0f, -20f)
            iconAnimator?.duration = MessageConstant.MAIN_ANIMATION_TIME
            iconAnimator?.repeatMode = ObjectAnimator.REVERSE
            iconAnimator?.repeatCount = 1
        }
        // 持久启用硬件加速图层，避免频繁切换导致的性能问题
        binding.titleLy2.logoLy.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        
        iconAnimator?.start()

        timerHandler = TimerHandler(MessageConstant.MAIN_ANIMATION_TIME_INTERVAL) {
            // 只在视频未播放或后台时执行动画
//            if (!isVideoPlaying()) {
                iconAnimator?.start()
//            }
        }
        timerHandler?.start()
    }
    
    /**
     * 检查视频是否正在播放iconAnimator
     */
    private fun isVideoPlaying(): Boolean {
         return try {
            val navHostFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
            val currentFragment = navHostFragment?.childFragmentManager?.fragments?.firstOrNull()
            // 检查是否是 LocalFragment 且可见
            if (currentFragment != null && currentFragment.isVisible) {
                // 进一步检查播放器状态（如果可能）
                val className = currentFragment.javaClass.simpleName
                className.contains("Local", ignoreCase = true)
            } else {
                false
            }
        } catch (e: Exception) {
            false
        }
    }

    override fun onPause() {
        super.onPause()
        timerHandler?.stop()
        viewModel.mJob?.cancel()
        viewModel.mJob = null
        showHideTitle(false)
    }

    private fun checkPermissions(request: Boolean = false): Boolean {
        var hasPermission = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            for (i in 0 until PERMISSIONS.size) {
                val permission = PERMISSIONS[i]
                if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                    hasPermission = false
                }
            }
            if (!hasPermission && request) {
                //
                this.requestPermissions(PERMISSIONS.toTypedArray(), REQUEST_CODE)
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // 检查是否有存储权限
                    val granted = Environment.isExternalStorageManager()
                    if (!granted) {
                        // 在activity中请求存储权限
                        val intent: Intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                            .setData(Uri.parse("package:$packageName"))
                        startActivityForResult(intent, 0)
                    }
                }
            }
        }

        return hasPermission
    }


    override fun show(tag: ArrayList<String>) {
        Timber.i("MainActivity show tag=$tag")
        try {
            binding.listSf.visibility = if (tag.contains(TAG_LIST)) View.VISIBLE else View.GONE
            binding.homeSf.visibility = if (tag.contains(TAG_HOME)) View.VISIBLE else View.GONE
        } catch (e: Exception) {
            Timber.e(e, "show() failed, button state may be stale")
        }
    }

    fun homeDelay() {
        // Activity已销毁时直接终止,避免GlobalScope重试形成对已销毁Activity的无限循环
        if (HopeUtils.isDestroy(this)) return
        this@MainActivity.runOnUiThread {
            try {
                home()
            } catch (e: Exception) {
                // home()内部已自行兜底(未恢复则挂pendingHome),这里仅记录,不再重试
                Timber.e(e, "homeDelay: home() threw unexpectedly")
            }
        }

    }

    override fun home() {
        // CMD_BACK_HOME通常来自详情页/播报页定时器finish的同步分发,执行时本Activity
        // 可能还没onResume(处于stopped态),此时commitNow会抛IllegalStateException;
        // 非RESUMED一律挂起,等onResume补执行
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            pendingHome = true
            Timber.i("home() deferred: activity not resumed, pending until onResume")
            return
        }
        doHome()
    }

    private fun doHome() {
        pendingHome = false
        try {
            navController.navigate(R.id.navigation_local, null)
            if (FlavorConfigUtil.isFlavorB())  binding.titleLy2.logoLy.visibility = View.VISIBLE
            // navigate内部commitNow同步执行,返回时"InteractiveFragment隐藏/LocalFragment显示"
            // 的onHiddenChanged回调已全部派发,此处显式重申TAG_LIST作为最终状态,
            // 避免回主页时与InteractiveFragment的show调用产生时序竞争导致list_btn停留在GONE
            show(arrayListOf(TAG_LIST))
        } catch (e: Exception) {
            Timber.e(e, "home() navigate failed, button state unchanged")
        }
    }

    private fun showHideTitle(isShow: Boolean = true) {
        if (FlavorConfigUtil.isFlavorB()) {
            showHideTitleFlavorB(isShow)
            return
        }
        if (isShow) {
            // 显示
            if (binding.titleLy2.logoLy.visibility == View.VISIBLE) {
//                viewModel.mScope?.cancel()
                viewModel.mJob?.cancel()
                viewModel.mJob = null
            } else {
//                binding.titleLy2.stationTv.startMarquee()
                binding.titleLy2.logoLy.visibility = View.VISIBLE
            }
            viewModel.mJob = viewModel.mScope.launch {
                System.out.println("showHideTitle delay start HideTitle")
                delay(MessageConstant.MAIN_TITLE_SHOW_TIME)
                this@MainActivity.runOnUiThread {
                    System.out.println("showHideTitle delay end HideTitle")
                    showHideTitle(false)
                }
            }
        } else {
            if (binding.titleLy2.logoLy.visibility != View.GONE){
                binding.titleLy2.logoLy.visibility = View.GONE
            }
        }
    }

    /**
     * flavorB标题栏切换:
     * false显示常规标题(欢迎语+服务时间+标题栏背景);
     * true(到站播报结束)隐藏标题栏背景,中间显示当前站点信息,右侧TextClock显示系统时间(年月日时分),
     * 显示MAIN_TITLE_SHOW_TIME后自动恢复常规标题
     */
    private fun showHideTitleFlavorB(isShow: Boolean) {
        // 标题栏背景相关控件为flavorB布局独有,用tag查找保证跨flavor编译安全
        val titleLy = binding.titleLy2.root.findViewWithTag<View>("title_bg_ly")
        val bgOverlay = binding.titleLy2.root.findViewWithTag<View>("title_bg_overlay")
        if (isShow) {
            titleLy?.background = null
            bgOverlay?.visibility = View.GONE
            binding.titleLy2.titleTv.visibility = View.GONE
            binding.titleLy2.timeTv.visibility = View.GONE
            binding.titleLy2.stationTv.visibility = View.VISIBLE
            binding.titleLy2.timeClock.visibility = View.VISIBLE
            viewModel.mJob?.cancel()
            viewModel.mJob = viewModel.mScope.launch {
                System.out.println("showHideTitle delay start HideTitle")
                delay(MessageConstant.MAIN_TITLE_SHOW_TIME)
                this@MainActivity.runOnUiThread {
                    System.out.println("showHideTitle delay end HideTitle")
                    showHideTitle(false)
                }
            }
        } else {
            titleLy?.setBackgroundResource(R.mipmap.ic_title_bg)
            bgOverlay?.visibility = View.VISIBLE
            binding.titleLy2.titleTv.visibility = View.VISIBLE
            binding.titleLy2.timeTv.visibility = View.GONE
            binding.titleLy2.stationTv.visibility = View.GONE
            binding.titleLy2.timeClock.visibility = View.GONE
        }
    }

}
