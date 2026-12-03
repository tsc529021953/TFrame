package com.sc.tmp_cw.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Network
import android.net.NetworkCapabilities
import android.os.*
import android.util.DisplayMetrics
import android.view.View
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.appcompat.widget.AppCompatSeekBar
import androidx.databinding.Observable
import androidx.databinding.ObservableField
import androidx.databinding.ObservableInt
import com.alibaba.android.arouter.facade.annotation.Route
import com.alibaba.android.arouter.launcher.ARouter
import com.dlong.dl10netassistant.OnNetThreadListener
//import com.dlong.dl10netassistant.UdpMultiThread
import com.google.gson.Gson
import com.nbhope.lib_frame.activity.LogActivity
import com.nbhope.lib_frame.app.AppManager
import com.nbhope.lib_frame.app.HopeBaseApp
import com.nbhope.lib_frame.event.RemoteMessageEvent
import com.nbhope.lib_frame.network.NetworkCallback
import com.nbhope.lib_frame.network.NetworkCallbackModule
import com.nbhope.lib_frame.utils.*
import com.nbhope.lib_frame.utils.toast.ToastUtil
import com.nbhope.phfame.utils.VoiceUtil
import com.petterp.floatingx.FloatingX
import com.petterp.floatingx.assist.FxGravity
import com.petterp.floatingx.assist.FxScopeType
import com.petterp.floatingx.listener.control.IFxAppControl
import com.sc.tmp_cw.R
import com.sc.tmp_cw.activity.*
import com.sc.tmp_cw.app.AppHope
import com.sc.tmp_cw.bean.CWInfo
import com.sc.tmp_cw.constant.MessageConstant
import com.sc.tmp_cw.inter.ITmpService
import com.sc.tmp_cw.weight.TcpClientThread
import com.sc.tmp_cw.weight.UdpMultiThread
import com.sc.tmp_cw.bean.WuhanProtocolConst
import com.sc.tmp_cw.service.WuhanProtocolParser
import com.sc.tmp_cw.utils.FlavorConfigUtil
import com.nbhope.lib_frame.utils.DataUtil
import com.nbhope.lib_frame.utils.SharedPreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File
import java.lang.ref.WeakReference
import java.util.*
import javax.inject.Inject


/**
 * @author  tsc
 * @date  2024/4/12 13:28
 * @version 0.0.0-1
 * @description
 * 添加SDK *
 * 配置文件 *
 * 隐藏界面 *
 * 定时测试
 * 混淆
 */
@Route(path = MessageConstant.ROUTH_TMP_SERVICE)
class TmpServiceImpl : ITmpService, Service() {

    companion object {
        const val TAG = "TTAG"

        var CHANNEL_ONE_NAME = "TmpServiceImpl"
        var CHANNEL_ONE_ID = TmpServiceImpl::class.java.simpleName
        const val SERVICE_NOTICE_ID = 101

        var SERVER_PORT = 16680
        var SERVER_IP = "234.55.66.80"

        var isFirstInitVoice = true
    }

    private val mBinder: IBinder = BaseBinder()

    lateinit var mScope: CoroutineScope

    lateinit var mainHandler: MainHandler

    private var timerHandler: TimerHandler? = null

    lateinit var networkCallback: NetworkCallback

    private var gson = Gson()

    private val MSG_FLOAT_SHOW = 100
    private val MSG_FLOAT_UPDATE = 101
    private val MSG_FLOAT_HIDE = 102
    private val CONNECT_MSG = 1002

    /*udp*/
    private var comThread: UdpMultiThread? = null
    /* 武汉协议 UDP 组播 (FlavorB) */
    private var wuhanUdpThread: UdpMultiThread? = null
    /* 武汉协议 TCP 客户端 (FlavorB) */
    private var tcpClientThread: TcpClientThread? = null
    /* 心跳协程 (FlavorB) */
    private var heartbeatJob: Job? = null
    private val HEARTBEAT_INTERVAL_MS = 2000L  // 2秒心跳

    var cwInfo = CWInfo()
    private var isFirstLink = true

    /*悬浮窗版块*/
    private lateinit var dm: DisplayMetrics
    private lateinit var fxAppControl : IFxAppControl
    private var rootView: View? = null
    private var iconIV: ImageView? = null // 主图标

//    @Inject
//    lateinit var spManager: SharedPreferencesManager

    override fun onCreate() {
        super.onCreate()
        initNotice()
        init(application)
        mScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        mainHandler = MainHandler(Looper.getMainLooper())
        networkCallback = (application as HopeBaseApp).getAppComponent().networkCallback
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            initFloat()
        } else {
            Timber.i("$TAG 版本太低，请重新适配 ${Build.VERSION.SDK_INT}")
        }
        networkCallback.registNetworkCallback(networkCallbackModule)
        Timber.i("XTAG service Create " + HopeUtils.getIP())
        initAppData(this) {
            rtspUrlObs.set(cwInfo.rtspUrl)
            if (NetworkUtil.isNetworkConnected(this))
                reBuild() // onCreate
            else {
                Timber.e("XTAG 网络未连接")
            }
        }
        urgentNotifyMsgObs.addOnPropertyChangedCallback(object : Observable.OnPropertyChangedCallback() {
            override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
                val m = urgentNotifyMsgObs.get()
                Timber.e("紧急通知 $m")
//                if (!m.isNullOrEmpty())
                LiveEBUtil.post(RemoteMessageEvent(MessageConstant.CMD_URGENT_NOTICE, m ?: ""))
                if (!m.isNullOrEmpty()) {
                    val top = AppManager.appManager?.topActivity ?: return
                    if (top::class.java.simpleName != UrgentNotifyActivity::class.java.simpleName
                        ) {
                        mainHandler.post {
                            ARouter.getInstance().build(MessageConstant.ROUTH_URGENT_NOTIFY).navigation(this@TmpServiceImpl)
                        }
                    }
                }
            }
        })
        stationNotifyObs.addOnPropertyChangedCallback(object : Observable.OnPropertyChangedCallback() {
            override fun onPropertyChanged(sender: Observable?, propertyId: Int) {
                val m = stationNotifyObs.get()
                val top = AppManager.appManager?.topActivity
                Timber.i("站点提示 $m top:${if (top == null) "null" else top!!::class.java.simpleName}")
                LiveEBUtil.post(RemoteMessageEvent(MessageConstant.CMD_STATION_NOTICE, m.toString() ?: ""))
                // flavorA: 不再跳转 StationNotifyActivity, 站名文案由 stationObs 更新,
                // 主页(MainActivity/module_title_info)观察 stationObs 直接刷新
                if (FlavorConfigUtil.isFlavorB()) {
                    handleStationNotifyFlavorB(m, top)
                }
            }
        })
        // 静音设置


//        stationObs.set("收到卡里的克拉斯打开的大是大非撒啊发发发")
    }

    /**
     * flavorB 进出站播报(武汉协议):
     * 1=预到站 → 只更新顶部文案(stationObs已在MessageHandler更新),不切界面
     * 2=到站   → 拉起StationNotifyActivity播放进站视频
     * 0=离站   → 拉起播放出站视频
     * 到站/出站信号均会持续下发(到站后开门声等无效帧穿插还会让信号重新触发):
     * 状态+站点信息不变时不重复拉起(视频播完界面已finish)
     */
    private fun handleStationNotifyFlavorB(m: Int, top: android.app.Activity?) {
        val topName = top?.javaClass?.simpleName
        when (m) {
            1 -> {
                // 预到站: 新一轮播报开始,只改文案不切界面
                lastShownNotifyKey = null
            }
            0, 2 -> {
                val station = stationObs.get()
                if (station.isNullOrEmpty()) return
                val key = "$m:$station"
                if (key == lastShownNotifyKey) return
                lastShownNotifyKey = key
                navigateStationNotify(topName)
            }
            else -> {
                // 无广播/无效状态(开门声/安全广播等映射-1): 保持去重记录,避免无效帧穿插导致信号重复拉起
            }
        }
    }

    /** flavorB: 上次已拉起播报界面的 状态+站点文案,用于到站/出站持续信号去重 */
    private var lastShownNotifyKey: String? = null

    private fun navigateStationNotify(topName: String?) {
        if (topName == null) return
        if (topName == UrgentNotifyActivity::class.java.simpleName
            || topName == StationNotifyActivity::class.java.simpleName
            || topName == SettingActivity::class.java.simpleName
            || topName == ParamActivity::class.java.simpleName
            || topName == PlatylistActivity::class.java.simpleName
            || topName == LogActivity::class.java.simpleName
        ) return
        mainHandler.post {
            ARouter.getInstance().build(MessageConstant.ROUTH_STATION_NOTIFY).navigation(this)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        timerHandler?.stop()
        release()
        // 取消服务协程作用域,终止消息处理/心跳/配置加载等在途任务,
        // 避免Service销毁后回调继续在已死实例上执行(如initAppData回调触发reBuild重建网络线程)
        mScope.cancel()
    }

    private fun initNotice() {
        var builder: Notification.Builder? = Notification.Builder(this)
        builder!!.setSmallIcon(R.drawable.logo).setWhen(System.currentTimeMillis())
        builder.setContentTitle("KeepAppAlive")
        builder.setContentText(resources.getString(R.string.app_name) + "服务 is running...")
//        startForeground(SPEECH_NOTICE_ID, builder.build())
//        // 如果觉得常驻通知栏体验不好
//        // 可以通过启动CancelNoticeService，将通知移除，oom_adj值不变
//        val intent = Intent(this, CancelNoticeService::class.java)
//        startService(intent)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            //修改安卓8.1以上系统报错
            var notificationChannel: NotificationChannel? = NotificationChannel(
                    CHANNEL_ONE_ID,
                    CHANNEL_ONE_NAME,
                    NotificationManager.IMPORTANCE_MIN
            )
            notificationChannel!!.enableLights(false)//如果使用中的设备支持通知灯，则说明此通知通道是否应显示灯
            notificationChannel.setShowBadge(false)//是否显示角标
            notificationChannel.lockscreenVisibility = Notification.VISIBILITY_SECRET
            var manager: NotificationManager? =
                    getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager?.createNotificationChannel(notificationChannel)
            builder.setChannelId(CHANNEL_ONE_ID)
            notificationChannel = null
            manager = null
        }
        startForeground(SERVICE_NOTICE_ID, builder.build())
    }

    override var stationStatusObs = ObservableField<String>("")
    override var stationObs = ObservableField<String>("")
    override var stationNotifyObs = ObservableInt(-1)
    override var timeObs = ObservableField<String>("")
    override var titleObs = ObservableField<String>("")
    override var rtspUrlObs = ObservableField<String>("")
    override var urgentNotifyMsgObs = ObservableField<String>("")

    override fun test(msg: String) {
        MessageHandler.test(msg, this)
    }

    private var onNetThreadListener = object : OnNetThreadListener {
        override fun onAcceptSocket(ipAddress: String) {
            // 不需要
        }

        override fun onConnectFailed(ipAddress: String) {
            // 打开端口失败
            Timber.i("onConnectFailed $ipAddress")
        }

        override fun onConnected(ipAddress: String) {
            // 打开端口成功
            Timber.i("onConnected $ipAddress")
        }

        override fun onDisconnect(ipAddress: String) {
            // 关闭UDP
            Timber.i("onDisconnect $ipAddress")
        }

        override fun onError(ipAddress: String, error: String) {
            // 发生错误
            Timber.i("onError $ipAddress $error")
        }

        override fun onReceive(ipAddress: String, port: Int, time: Long, data: ByteArray) {
            // 接受到信息，ipAddress消息来源地址，port消息来源端口，time消息到达时间，data消息内容
            try {
                var msg = DataUtil.byteArray2HexString(data)
                Timber.i("onReceive $ipAddress $port $time ${data.size} $msg")
                // 判断是否是hex
                mScope.launch {
                    MessageHandler.handleMessage(msg, this@TmpServiceImpl)
                }
            } catch (e: Exception) {
                Timber.e("onReceive err ${e.message}")
            }
        }
    }

    override fun init(context: Context?) {

    }

    /**
     * 重建网络线程。加同步:initAppData回调跑在IO协程、NetworkCallback.onAvailable
     * 跑在系统回调线程,两个入口可并发进入;不加锁会同时通过判空各自建一套线程
     * (MulticastSocket默认SO_REUSEADDR同端口双绑不报错),组播报文被重复处理。
     * release()同步加锁,防止与onDestroy的清理交错。
     */
    @Synchronized
    override fun reBuild() {
        try {
            release()
        } catch (e: Exception) {
            Timber.e("tcpBroadThread close fail ${e.message}")
        }
        try {
            isFirstLink = false

            // ===== 根据风味启动不同的网络连接 =====
            if (FlavorConfigUtil.isFlavorA()) {
                // FlavorA: 旧协议 UDP 组播
                // FlavorA 暂时移除所有对接
//                if (comThread == null) {
//                    Timber.i("组播创建 $SERVER_IP $SERVER_PORT")
//                    comThread = UdpMultiThread(SERVER_IP, SERVER_PORT, onNetThreadListener)
//                }
//                comThread?.start()
            } else {
                // FlavorB: 武汉协议 — TCP + 武汉UDP组播 + 心跳
                // 同时保留旧协议监听以兼容
                if (comThread == null) {
                    Timber.i("旧协议组播创建 $SERVER_IP $SERVER_PORT")
                    comThread = UdpMultiThread(SERVER_IP, SERVER_PORT, onNetThreadListener)
                }
                comThread?.start()

                // 武汉协议 UDP 组播监听 (接收PISC消息)
                val wuhanRxIp = cwInfo.wuhanUdpRxIp
                val wuhanRxPort = cwInfo.wuhanUdpRxPort
                if (wuhanUdpThread == null) {
                    Timber.i("武汉UDP组播创建 $wuhanRxIp:$wuhanRxPort")
                    wuhanUdpThread = UdpMultiThread(wuhanRxIp, wuhanRxPort, onWuhanUdpListener)
                }
                wuhanUdpThread?.start()

                // 武汉协议 TCP 连接
                val tcpIp = cwInfo.tcpServerIp
                val tcpPort = cwInfo.tcpServerPort
                Timber.i("武汉TCP连接 $tcpIp:$tcpPort")
                startTcpClient(tcpIp, tcpPort)

                // 启动心跳
                startHeartbeat()

                Timber.i("武汉协议 (FlavorB) 网络已启动: TCP=$tcpIp:$tcpPort, UDP_RX=$wuhanRxIp:$wuhanRxPort")
            }
        } catch (e: Exception) {
            Timber.e("网络创建失败 ${e.message}")
        }
    }

    override fun write(msg: String) {

    }

    fun getStationStr(id: Int): String {
        if (cwInfo != null && !cwInfo.stations.isNullOrEmpty()) {
            val item = cwInfo.stations!!.find { it.id == id }
            if (item != null) {
                return "${item.cn} ${item.en}"
            }
        }
        return ""
    }

    fun getUrgentNotifyStr(id: Int): String {
        if (cwInfo != null && !cwInfo.urgentNotify.isNullOrEmpty()) {
            val item = cwInfo.urgentNotify!!.find { it.id == id }
            if (item != null) {
                return item.msg
            } else if (id != 255) {
//                return "序号${id}暂未定义！"
                return "本紧急通知未定义，请更新配置!"
            }
        }
        return ""
    }

    /** 同步原因见reBuild()注释(与reBuild/onDestroy的清理互斥) */
    @Synchronized
    private fun release() {
        // 注意:不能调stop()——BaseNetThread未覆写stop,会解析到Thread.stop(),
        // Android上直接抛UnsupportedOperationException,导致release在第一句中断,
        // close()(置isRun+关socket唤醒receive)才是唯一有效的协作停止路径
        try {
            comThread?.close()
        } catch (e: Exception) {
            Timber.e("comThread close fail ${e.message}")
        }
        comThread = null

        // 释放武汉协议资源
        stopHeartbeat()
        stopTcpClient()
        try {
            wuhanUdpThread?.close()
        } catch (e: Exception) {
            Timber.e("wuhanUdpThread close fail ${e.message}")
        }
        wuhanUdpThread = null
    }

    // ===== 武汉协议 (FlavorB) 网络监听 =====

    /** 武汉 UDP 组播监听器 */
    private val onWuhanUdpListener = object : OnNetThreadListener {
        override fun onAcceptSocket(ipAddress: String) {}
        override fun onConnectFailed(ipAddress: String) {
            Timber.i("武汉UDP onConnectFailed $ipAddress")
        }
        override fun onConnected(ipAddress: String) {
            Timber.i("武汉UDP onConnected $ipAddress")
        }
        override fun onDisconnect(ipAddress: String) {
            Timber.i("武汉UDP onDisconnect $ipAddress")
        }
        override fun onError(ipAddress: String, error: String) {
            Timber.i("武汉UDP onError $ipAddress $error")
        }
        override fun onReceive(ipAddress: String, port: Int, time: Long, data: ByteArray) {
            try {
                val msg = DataUtil.byteArray2HexString(data)
                Timber.i("武汉UDP onReceive $ipAddress $port ${data.size} $msg")
                mScope.launch {
                    MessageHandler.handleMessage(msg, this@TmpServiceImpl)
                }
            } catch (e: Exception) {
                Timber.e("武汉UDP onReceive err ${e.message}")
            }
        }
    }

    /** 启动 TCP 客户端 */
    private fun startTcpClient(ip: String, port: Int) {
        stopTcpClient()
        tcpClientThread = TcpClientThread(
            serverIp = ip,
            serverPort = port,
            onDataReceived = { data ->
                try {
                    val msg = DataUtil.byteArray2HexString(data)
                    Timber.i("武汉TCP 收到: ${data.size}字节 $msg")
                    mScope.launch {
                        MessageHandler.handleMessage(msg, this@TmpServiceImpl)
                    }
                } catch (e: Exception) {
                    Timber.e("武汉TCP 数据处理异常 ${e.message}")
                }
            },
            onConnected = {
                Timber.i("武汉TCP 已连接")
                // TCP连接后立即发送注册心跳
                sendWuhanHeartbeat()
            },
            onDisconnected = {
                Timber.i("武汉TCP 已断开")
            },
            onError = { error ->
                Timber.e("武汉TCP 错误: $error")
            }
        )
        tcpClientThread?.start()
    }

    /** 停止 TCP 客户端 */
    private fun stopTcpClient() {
        try {
            tcpClientThread?.stopClient()
        } catch (e: Exception) {
            Timber.e("stopTcpClient err ${e.message}")
        }
        tcpClientThread = null
    }

    /** 启动心跳定时器 (IO协程, 避免主线程网络操作) */
    private fun startHeartbeat() {
        stopHeartbeat()
        heartbeatJob = mScope.launch {
            while (isActive) {
                sendWuhanHeartbeat()
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
        Timber.i("武汉心跳已启动 间隔=${HEARTBEAT_INTERVAL_MS}ms")
    }

    /** 停止心跳定时器 */
    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    /** 发送武汉协议 0xA1 心跳帧 */
    private fun sendWuhanHeartbeat() {
        try {
            val frame = WuhanProtocolParser.buildHeartbeatA1(
                deviceId = cwInfo.deviceId,
                carriagePosition = cwInfo.carriagePosition,
                loadRate = 0,           // 由外部更新
                swVerMajor = 1,
                swVerMinor = 0,
                flags = 0x01,           // Bit0=在线
                cpuUsage = 0,
                deviceType = WuhanProtocolConst.DEV_TYPE_DPLCD,
                cpuTemp = 0,
                lineId = 0,             // 由PISC下发后更新
                routeId = 0,
                direction = 0,
                startStationId = 0,
                endStationId = 0,
                currentStationId = 0,
                nextStationId = 0,
                sourceId = cwInfo.deviceId.toByte()
            )

            // 优先通过 TCP 发送
            val tcpOk = tcpClientThread?.send(frame) ?: false
            if (!tcpOk) {
                // TCP不可用时通过武汉UDP组播发送
                wuhanUdpThread?.send(cwInfo.wuhanUdpTxIp, cwInfo.wuhanUdpTxPort, frame)
                Timber.d("武汉心跳 通过UDP发送")
            } else {
                Timber.d("武汉心跳 通过TCP发送")
            }
        } catch (e: Exception) {
            Timber.e("武汉心跳发送失败 ${e.message}")
        }
    }

    /*方法*/
    private fun setStation(station: String) {
        stationObs.set(station)
    }


    /**/

    inner class MainHandler(looper: Looper) : Handler(looper) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_FLOAT_HIDE -> {
                    FloatingX.control().hide()
                    mainHandler.removeMessages(MSG_FLOAT_HIDE)
                }

                MSG_FLOAT_SHOW -> {
                    FloatingX.control().show()
                    mainHandler.removeMessages(MSG_FLOAT_SHOW)
                    initView()
                }
            }
        }
    }

    override fun onBind(p0: Intent?): IBinder? {
        return this.mBinder
    }

    inner class BaseBinder : Binder() {
        fun getPaintService(): TmpServiceImpl {
            return WeakReference(this@TmpServiceImpl).get()!!
        }
    }

    var networkCallbackModule: NetworkCallbackModule = object : NetworkCallbackModule {
        override fun onAvailable(network: Network?) {
            Timber.i("网络连接")
//            if (!isFirstLink)
                reBuild() // 联网
        }

        override fun onLost(network: Network?) {
            Timber.i("网络断开")
        }

        override fun onCapabilitiesChanged(network: Network?, networkCapabilities: NetworkCapabilities) {
            if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                when {
                    networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                        Timber.i("onCapabilitiesChanged: 网络类型为wifi")
                    }

                    networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> {
                        Timber.i("onCapabilitiesChanged: 网络类型为以太网")
                    }

                    else -> {
                        Timber.i("onCapabilitiesChanged: 其他网络")
                    }
                }
            }
        }
    }

    fun initAppData(context: Context, callback: () -> Unit) {
        mScope.launch {
            var path = Environment.getExternalStorageDirectory().absolutePath + MessageConstant.PATH_BASE_FILE
            var file = File(path)
            val analysis = { msg: String? ->
//                System.out.println(msg?.replace(" ", "")?.replace("\n", "") ?: "")
                if (msg != null) {
                    Timber.i("AppInfo读取完成")
                    try {
                        if (gson == null) gson = Gson()
                        cwInfo = gson.fromJson(msg, CWInfo::class.java)
                        SERVER_PORT = cwInfo.port
                        SERVER_IP = cwInfo.ip
                        titleObs.set(cwInfo.title)
                        // flavorB 时优先读取 SP 中的标题配置
                        if (FlavorConfigUtil.isFlavorB()) {
                            val spManager = (application as HopeBaseApp).spManager
                            val spTitle = spManager.getString(MessageConstant.SP_TITLE, "")
                            if (spTitle.isNotEmpty()) {
                                titleObs.set(spTitle)
                            }
                        }
                        Timber.e("配置文件解析成功 $cwInfo")
                    } catch (e: Exception) {
                        Timber.e("配置文件存在问题 ${e.message}")
                        e.printStackTrace()
                        try {
                            ToastUtil.showS("配置文件解析存在问题，请确认")
                        } catch (e: Exception) {}
                    }
                }
                callback.invoke()
            }
            val copyFun = {
                val json = FileUtil.getFromAssets(MessageConstant.PATH_CONFIG_FILE, context)
                analysis.invoke(json)
                val res = FileUtil.copyAssetFile(context, MessageConstant.PATH_CONFIG_FILE, path)
                Timber.i("KTAG copyFun $res")
            }
            path += MessageConstant.PATH_CONFIG_FILE
            if (!file.exists()) {
                file.mkdirs()
                Timber.i("KTAG 路径不存在 $path")
                // copy
                copyFun.invoke()
            } else {
                file = File(path)
                if (file.exists()) {
                    val json = FileUtil.readFile(path)
                    analysis.invoke(json)
                } else {
                    copyFun.invoke()
                }
            }
        }
    }

    /*悬浮窗版块*/

    @RequiresApi(Build.VERSION_CODES.M)
    fun initFloat() {
        dm = application.resources.displayMetrics
        var y = Random().nextInt(20)
        System.out.println("y pos $y ${if (y == 0) 0f else (dm.heightPixels / y).toFloat()}")
        fxAppControl = FloatingX.install {
            setContext(application)
            setLayout(R.layout.float_view)
            // 系统浮窗记得声明权限
//            setY(if (y == 0) 0f else (dm.heightPixels / y).toFloat())
//            setX(dm.widthPixels.toFloat())
//            if (y == 0) 0f else (dm.heightPixels / y).toFloat()
//            - resources.getDimension(R.dimen.float_icon_size)
            setXY(dm.widthPixels.toFloat() , dm.heightPixels- resources.getDimension(R.dimen.float_icon_size))
            setScopeType(FxScopeType.SYSTEM)
            setGravity(FxGravity.RIGHT_OR_BOTTOM)
//            setViewLifecycle(object : IFxViewLifecycle {
//                override fun initView(view: View) {
//                    //这里初始化
//                    initView()
//                }
//            })
//            setEnableLog(true)
//            setOnClickListener {
//                Timber.i("FTAG click $it ${FloatingX.control().getView()}")
//                // 如果显示，则隐藏
//            }
        }

//        showFloat()
//        hideFloat(0)
    }

    fun initView() {
        Timber.i("iconIV initView")
        if (rootView == null) {
            rootView = FloatingX.control().getView()
            iconIV = rootView?.findViewById<ImageView>(R.id.icon_iv)
//            rootView!!.setOnTouchListener { view, motionEvent ->
////                hideTimer = 0
//                return@setOnTouchListener false
//            }

            iconIV?.setOnClickListener {
                // 触发返回事件
                System.out.println("iconIV click")
                mScope.launch {
                    AppUtils.runBack(this@TmpServiceImpl)
                }
            }
        }
    }

    override fun showFloat() {
        System.out.println("iconIV showFloat")
        mainHandler.removeMessages(MSG_FLOAT_HIDE)
        mainHandler.sendEmptyMessage(MSG_FLOAT_SHOW)
    }

    override fun hideFloat(delayMillis: Long) {
        mainHandler.sendEmptyMessage(MSG_FLOAT_HIDE)
    }

    override fun getCWInfo(): CWInfo {
        return cwInfo
    }
}
