package com.vnimy.zerotier.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.preference.PreferenceManager;
import android.util.Log;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.zerotier.sdk.Event;
import com.zerotier.sdk.EventListener;
import com.zerotier.sdk.Node;
import com.zerotier.sdk.NodeStatus;
import com.zerotier.sdk.ResultCode;
import com.zerotier.sdk.VirtualNetworkConfig;
import com.zerotier.sdk.VirtualNetworkConfigListener;
import com.zerotier.sdk.VirtualNetworkConfigOperation;
import com.zerotier.sdk.VirtualNetworkStatus;

import com.vnimy.zerotier.R;
import com.vnimy.zerotier.ZeroTierApplication;
import com.vnimy.zerotier.events.AfterJoinNetworkEvent;
import com.vnimy.zerotier.events.ErrorEvent;
import com.vnimy.zerotier.events.IsServiceRunningReplyEvent;
import com.vnimy.zerotier.events.IsServiceRunningRequestEvent;
import com.vnimy.zerotier.events.ManualDisconnectEvent;
import com.vnimy.zerotier.events.NetworkConfigChangedByUserEvent;
import com.vnimy.zerotier.events.NetworkListReplyEvent;
import com.vnimy.zerotier.events.NetworkListRequestEvent;
import com.vnimy.zerotier.events.NetworkReconfigureEvent;
import com.vnimy.zerotier.events.NodeDestroyedEvent;
import com.vnimy.zerotier.events.NodeIDEvent;
import com.vnimy.zerotier.events.NodeStatusEvent;
import com.vnimy.zerotier.events.NodeStatusRequestEvent;
import com.vnimy.zerotier.events.OrbitMoonEvent;
import com.vnimy.zerotier.events.PeerInfoReplyEvent;
import com.vnimy.zerotier.events.PeerInfoRequestEvent;
import com.vnimy.zerotier.events.ServiceSnapshot;
import com.vnimy.zerotier.events.StopEvent;
import com.vnimy.zerotier.events.VPNErrorEvent;
import com.vnimy.zerotier.events.VirtualNetworkConfigChangedEvent;
import com.vnimy.zerotier.events.VirtualNetworkConfigReplyEvent;
import com.vnimy.zerotier.events.VirtualNetworkConfigRequestEvent;
import com.vnimy.zerotier.model.AppNode;
import com.vnimy.zerotier.model.MoonOrbit;
import com.vnimy.zerotier.model.Network;
import com.vnimy.zerotier.model.NetworkDao;
import com.vnimy.zerotier.model.type.DNSMode;
import com.vnimy.zerotier.ui.NetworkListActivity;
import com.vnimy.zerotier.util.Constants;
import com.vnimy.zerotier.util.DatabaseUtils;
import com.vnimy.zerotier.util.DiagnosticLogger;
import com.vnimy.zerotier.util.InetAddressUtils;
import com.vnimy.zerotier.util.NetworkInfoUtils;
import com.vnimy.zerotier.util.PlanetSyncer;
import com.vnimy.zerotier.util.StringUtils;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.BindException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * ZeroTier Android VPN 核心服务（PS Portal 适配加固版）。
 *
 * Modified for PS Portal edition (2027-01-01):
 * - 异步执行 Planet 同步与 Node 初始化，避免主线程 NetworkOnMainThreadException / ANR
 * - 增强 Wi-Fi 切换 / 休眠唤醒恢复（重建并重保护 UDP socket、更新 underlyingNetworks、立即唤醒后台任务）
 * - 仅在网络授权成功（NETWORK_STATUS_OK）且获得分配 IP 后建立 TUN 并标记已连通，杜绝误报
 * - 修复后台线程 Toast、startId==3 误判、以及 10 位 Node ID 补零格式化
 */
public class ZeroTierOneService extends VpnService implements Runnable, EventListener, VirtualNetworkConfigListener {
    public static final int MSG_JOIN_NETWORK = 1;
    public static final int MSG_LEAVE_NETWORK = 2;
    public static final String ZT1_NETWORK_ID = "com.zerotier.one.network_id";
    public static final String ZT1_USE_DEFAULT_ROUTE = "com.zerotier.one.use_default_route";
    private static final String[] DISALLOWED_APPS = {"com.android.vending"};
    private static final String TAG = "ZT1_Service";
    private static final int ZT_NOTIFICATION_TAG = 5919812;

    public static final String ACTION_DISCONNECT = "com.vnimy.zerotier.action.DISCONNECT";

    public static final int STATE_IDLE = 0;
    public static final int STATE_CONNECTING = 1;
    public static final int STATE_CONNECTED = 2;

    private static volatile int connectionState = STATE_IDLE;
    private static volatile ServiceSnapshot latestSnapshot = ServiceSnapshot.idle(null, null);

    public static int getConnectionState() {
        return connectionState;
    }

    public static ServiceSnapshot getLatestSnapshot() {
        return latestSnapshot;
    }

    private final IBinder mBinder = new ZeroTierBinder();
    private final DataStore dataStore = new DataStore(this);
    private final EventBus eventBus = EventBus.getDefault();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService startupExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "ZT1-Start"));
    private final AtomicInteger sessionGeneration = new AtomicInteger(0);
    private final Object backgroundWaitLock = new Object();
    private final Map<Long, VirtualNetworkConfig> virtualNetworkConfigMap = new HashMap<>();

    FileInputStream in;
    FileOutputStream out;
    volatile DatagramSocket svrSocket;
    ParcelFileDescriptor vpnSocket;

    private int bindCount = 0;
    private boolean disableIPv6 = false;
    private int mStartID = -1;
    private volatile long networkId = 0;
    private volatile long nextBackgroundTaskDeadline = 0;
    private volatile Node node;
    private volatile String lastError = null;
    private volatile String cachedNodeId = null;
    private volatile boolean cachedNodeOnline = false;
    private volatile String cachedCoreVersion = null;
    private volatile long lastSocketRecoveryMs = 0L;
    private volatile String appliedTunnelFingerprint = null;
    private BroadcastReceiver wakeupReceiver = null;

    private NotificationManager notificationManager;
    private TunTapAdapter tunTapAdapter;
    private UdpCom udpCom;
    private Thread udpThread;
    private Thread vpnThread;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private final Set<android.net.Network> physicalNetworks = new LinkedHashSet<>();

    public VirtualNetworkConfig getVirtualNetworkConfig(long j) {
        synchronized (this.virtualNetworkConfigMap) {
            return this.virtualNetworkConfigMap.get(j);
        }
    }

    public VirtualNetworkConfig setVirtualNetworkConfig(long j, VirtualNetworkConfig virtualNetworkConfig) {
        synchronized (this.virtualNetworkConfigMap) {
            return this.virtualNetworkConfigMap.put(j, virtualNetworkConfig);
        }
    }

    public VirtualNetworkConfig clearVirtualNetworkConfig(long j) {
        synchronized (this.virtualNetworkConfigMap) {
            return this.virtualNetworkConfigMap.remove(j);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        Log.d(TAG, "Bound by: " + getPackageManager().getNameForUid(Binder.getCallingUid()));
        this.bindCount++;
        return this.mBinder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Log.d(TAG, "Unbound by: " + getPackageManager().getNameForUid(Binder.getCallingUid()));
        this.bindCount--;
        return false;
    }

    protected void setNextBackgroundTaskDeadline(long j) {
        synchronized (this.backgroundWaitLock) {
            this.nextBackgroundTaskDeadline = j;
            this.backgroundWaitLock.notifyAll();
        }
    }

    private void wakeBackgroundTasks() {
        setNextBackgroundTaskDeadline(0L);
    }

    private void showToastOnMain(String message, int duration) {
        if (message == null || message.isEmpty()) {
            return;
        }
        this.mainHandler.post(() -> Toast.makeText(getApplicationContext(), message, duration).show());
    }

    private void showToastOnMain(int resId, int duration) {
        this.mainHandler.post(() -> Toast.makeText(getApplicationContext(), resId, duration).show());
    }

    private String formatNodeId(long address) {
        return String.format(Locale.US, "%010x", address & 0xffffffffffL);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        long targetNetworkId;
        Log.d(TAG, "onStartCommand startId=" + startId);
        if (intent != null && ACTION_DISCONNECT.equals(intent.getAction())) {
            DiagnosticLogger.info("VPN", "收到断开请求（通知栏/外部动作）");
            stopZeroTier();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent == null) {
            Log.e(TAG, "NULL intent. Cannot start");
            return START_NOT_STICKY;
        }
        this.mStartID = startId;

        registerNetworkMonitor();
        registerWakeupReceiver();
        if (!this.eventBus.isRegistered(this)) {
            this.eventBus.register(this);
        }

        if (intent.hasExtra(ZT1_NETWORK_ID)) {
            targetNetworkId = intent.getLongExtra(ZT1_NETWORK_ID, 0);
        } else {
            targetNetworkId = findLastActivatedNetworkId();
        }
        if (targetNetworkId == 0) {
            Log.e(TAG, "Network ID not provided to service");
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        var preferences = PreferenceManager.getDefaultSharedPreferences(this);
        boolean useCellularData = preferences.getBoolean(Constants.PREF_NETWORK_USE_CELLULAR_DATA, false);
        this.disableIPv6 = preferences.getBoolean(Constants.PREF_NETWORK_DISABLE_IPV6, false);
        var currentNetworkInfo = NetworkInfoUtils.getNetworkInfoCurrentConnection(this);

        if (currentNetworkInfo == NetworkInfoUtils.CurrentConnection.CONNECTION_NONE) {
            this.lastError = getString(R.string.toast_no_network);
            DiagnosticLogger.warn("VPN", "无可用网络连接，无法启动 ZeroTier");
            publishSnapshot();
            showToastOnMain(R.string.toast_no_network, Toast.LENGTH_SHORT);
            stopSelf(this.mStartID);
            return START_NOT_STICKY;
        } else if (currentNetworkInfo == NetworkInfoUtils.CurrentConnection.CONNECTION_MOBILE && !useCellularData) {
            this.lastError = getString(R.string.toast_mobile_data);
            DiagnosticLogger.warn("VPN", "当前为移动网络且未允许移动数据");
            publishSnapshot();
            showToastOnMain(R.string.toast_mobile_data, Toast.LENGTH_LONG);
            stopSelf(this.mStartID);
            return START_NOT_STICKY;
        }

        // 先启动前台通知占位，防止后台/异步初始化期间被系统回收
        startForegroundCompat(buildNotification(getString(R.string.status_connecting_short)));

        this.networkId = targetNetworkId;
        this.lastError = null;
        setConnectionState(STATE_CONNECTING);
        publishSnapshot();

        final int gen = this.sessionGeneration.incrementAndGet();
        final long nwid = targetNetworkId;
        DiagnosticLogger.info("VPN", "准备启动 ZeroTier 服务，目标网络: " + com.zerotier.sdk.util.StringUtils.networkIdToString(nwid)
                + "，Planet=" + (PlanetSyncManager.isUsingCustomPlanet(this) ? "自定义" : "官方"));

        this.startupExecutor.execute(() -> startZeroTierAsync(gen, nwid));
        return START_STICKY;
    }

    private long findLastActivatedNetworkId() {
        DatabaseUtils.readLock.lock();
        try {
            var daoSession = ((ZeroTierApplication) getApplication()).getDaoSession();
            daoSession.clear();
            var lastActivatedNetworks = daoSession.getNetworkDao().queryBuilder()
                    .where(NetworkDao.Properties.LastActivated.eq(true))
                    .list();
            if (lastActivatedNetworks == null || lastActivatedNetworks.isEmpty()) {
                return 0L;
            }
            return lastActivatedNetworks.get(0).getNetworkId();
        } finally {
            DatabaseUtils.readLock.unlock();
        }
    }

    private void startZeroTierAsync(int gen, long targetNetworkId) {
        if (gen != this.sessionGeneration.get()) {
            return;
        }
        synchronized (this) {
            if (gen != this.sessionGeneration.get()) {
                return;
            }
            try {
                if (this.svrSocket == null || this.svrSocket.isClosed()) {
                    this.svrSocket = createAndProtectUdpSocket();
                } else if (!protect(this.svrSocket)) {
                    DiagnosticLogger.warn("VPN", "UDP socket 重新 protect 失败，尝试重建");
                    this.svrSocket = createAndProtectUdpSocket();
                }

                if (this.node == null) {
                    // 后台线程执行 Planet 同步（未开启自动更新且已有有效文件时不会触发网络请求）
                    notifyPlanetSyncResult(PlanetSyncManager.syncBeforeStart(this));

                    this.udpCom = new UdpCom(this, this.svrSocket);
                    this.tunTapAdapter = new TunTapAdapter(this, targetNetworkId);

                    this.node = new Node(System.currentTimeMillis());
                    var result = this.node.init(this.dataStore, this.dataStore, this.udpCom, this, this.tunTapAdapter, this, null);

                    if (result != ResultCode.RESULT_OK) {
                        this.lastError = "ZeroTier 核心初始化失败: " + result;
                        DiagnosticLogger.error("CORE", this.lastError);
                        this.node = null;
                        setConnectionState(STATE_IDLE);
                        publishSnapshot();
                        this.eventBus.post(new VPNErrorEvent(this.lastError));
                        stopSelf(this.mStartID);
                        return;
                    }

                    long address = this.node.address();
                    String nodeIdStr = formatNodeId(address);
                    this.cachedNodeId = nodeIdStr;
                    this.cachedCoreVersion = StringUtils.toString(this.node.getVersion());
                    DiagnosticLogger.info("CORE", "ZeroTierOne 初始化成功，NodeID=" + nodeIdStr + ", Core=" + this.cachedCoreVersion
                            + ", Planet=" + (PlanetSyncManager.isUsingCustomPlanet(this) ? "custom" : "official"));

                    persistAppNode(address, nodeIdStr);
                    this.eventBus.post(new NodeIDEvent(address));
                    this.onNodeStatusRequest(null);

                    this.udpCom.setNode(this.node);
                    this.tunTapAdapter.setNode(this.node);

                    var udpListenThread = new Thread(this.udpCom, "UDP Communication Thread");
                    this.udpThread = udpListenThread;
                    udpListenThread.start();
                }

                if (this.vpnThread == null || !this.vpnThread.isAlive()) {
                    var bgThread = new Thread(this, "ZeroTier Service Thread");
                    this.vpnThread = bgThread;
                    bgThread.start();
                }

                if (this.udpThread != null && !this.udpThread.isAlive()) {
                    var udpListenThread = new Thread(this.udpCom, "UDP Communication Thread");
                    this.udpThread = udpListenThread;
                    udpListenThread.start();
                }
            } catch (Exception e) {
                this.lastError = "启动 ZeroTier 异常: " + e.getMessage();
                DiagnosticLogger.error("VPN", this.lastError);
                Log.e(TAG, "Failed to start ZeroTier", e);
                setConnectionState(STATE_IDLE);
                publishSnapshot();
                this.eventBus.post(new VPNErrorEvent(this.lastError));
                stopSelf(this.mStartID);
                return;
            }
        }
        joinNetwork(targetNetworkId);
        publishSnapshot();
    }

    private DatagramSocket createAndProtectUdpSocket() throws Exception {
        DatagramSocket socket = new DatagramSocket(null);
        socket.setReuseAddress(true);
        socket.setSoTimeout(1000);
        try {
            socket.bind(new InetSocketAddress(9994));
        } catch (BindException e) {
            DiagnosticLogger.warn("UDP", "端口 9994 被占用，回退至系统分配端口");
            socket.bind(new InetSocketAddress(0));
        }
        if (!protect(socket)) {
            DiagnosticLogger.warn("VPN", "protect(UDP socket) 返回 false");
        }
        return socket;
    }

    private void persistAppNode(long address, String nodeIdStr) {
        DatabaseUtils.writeLock.lock();
        try {
            var appNodeDao = ((ZeroTierApplication) getApplication()).getDaoSession().getAppNodeDao();
            var nodesList = appNodeDao.queryBuilder().build().forCurrentThread().list();
            if (nodesList.isEmpty()) {
                var appNode = new AppNode();
                appNode.setNodeId(address);
                appNode.setNodeIdStr(nodeIdStr);
                appNodeDao.insert(appNode);
            } else {
                var appNode = nodesList.get(0);
                appNode.setNodeId(address);
                appNode.setNodeIdStr(nodeIdStr);
                appNodeDao.save(appNode);
            }
        } finally {
            DatabaseUtils.writeLock.unlock();
        }
    }

    private void notifyPlanetSyncResult(PlanetSyncer.Result result) {
        if (result == null || result.success) {
            return;
        }
        Log.w(TAG, "Planet sync failed: " + result.message);
        String message = getString(R.string.planet_sync_fallback,
                PlanetSyncManager.fallbackDescription(this));
        showToastOnMain(message, Toast.LENGTH_LONG);
    }

    private void registerNetworkMonitor() {
        if (this.networkCallback != null) {
            return;
        }
        var manager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) {
            return;
        }
        this.connectivityManager = manager;
        var request = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build();
        var callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(android.net.Network network) {
                synchronized (physicalNetworks) {
                    physicalNetworks.add(network);
                }
                onPhysicalNetworksChanged("onAvailable");
            }

            @Override
            public void onLost(android.net.Network network) {
                synchronized (physicalNetworks) {
                    physicalNetworks.remove(network);
                }
                onPhysicalNetworksChanged("onLost");
            }

            @Override
            public void onLinkPropertiesChanged(android.net.Network network, LinkProperties linkProperties) {
                onPhysicalNetworksChanged("onLinkPropertiesChanged");
            }
        };
        try {
            manager.registerNetworkCallback(request, callback);
            this.networkCallback = callback;
            DiagnosticLogger.info("NET", "已注册物理网络变化监听（支持 Wi-Fi 切换/断网重连）");
        } catch (Exception e) {
            Log.w(TAG, "Unable to register network callback", e);
        }
    }

    private void unregisterNetworkMonitor() {
        if (this.connectivityManager != null && this.networkCallback != null) {
            try {
                this.connectivityManager.unregisterNetworkCallback(this.networkCallback);
            } catch (Exception e) {
                Log.w(TAG, "Unable to unregister network callback", e);
            }
        }
        this.networkCallback = null;
        synchronized (this.physicalNetworks) {
            this.physicalNetworks.clear();
        }
    }

    /**
     * 监听休眠唤醒 / 亮屏 / Doze 退出事件，快速恢复 UDP socket 保护并触发 ZeroTier 后台重握手。
     */
    private void registerWakeupReceiver() {
        if (this.wakeupReceiver != null) {
            return;
        }
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || node == null) {
                    return;
                }
                String action = intent.getAction();
                if (Intent.ACTION_SCREEN_ON.equals(action)
                        || PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED.equals(action)) {
                    DiagnosticLogger.info("NET", "检测到系统唤醒/亮屏 (" + action + ")，校验 UDP 链路并触发重连");
                    if (svrSocket == null || svrSocket.isClosed() || !protect(svrSocket)) {
                        requestSocketRecovery("休眠唤醒后重建 UDP socket");
                    } else {
                        ensureUdpThreadAlive();
                        wakeBackgroundTasks();
                    }
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            filter.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(receiver, filter);
            }
            this.wakeupReceiver = receiver;
        } catch (Exception e) {
            Log.w(TAG, "Unable to register wakeup receiver", e);
        }
    }

    private void unregisterWakeupReceiver() {
        if (this.wakeupReceiver != null) {
            try {
                unregisterReceiver(this.wakeupReceiver);
            } catch (Exception ignored) {
            }
            this.wakeupReceiver = null;
        }
    }

    private void onPhysicalNetworksChanged(String reason) {
        if (this.node == null || this.connectivityManager == null) {
            return;
        }
        boolean hasCellular = false;
        boolean hasOther = false;
        List<android.net.Network> snapshotNets;
        synchronized (this.physicalNetworks) {
            snapshotNets = new ArrayList<>(this.physicalNetworks);
        }
        for (android.net.Network network : snapshotNets) {
            var capabilities = this.connectivityManager.getNetworkCapabilities(network);
            if (capabilities == null) {
                continue;
            }
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                hasCellular = true;
            } else {
                hasOther = true;
            }
        }

        if (!hasCellular && !hasOther) {
            DiagnosticLogger.warn("NET", "物理网络已断开（" + reason + "），等待网络恢复自动重连");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                try {
                    setUnderlyingNetworks(null);
                } catch (Exception ignored) {
                }
            }
            publishSnapshot();
            return;
        }

        boolean useCellularData = PreferenceManager.getDefaultSharedPreferences(this)
                .getBoolean(Constants.PREF_NETWORK_USE_CELLULAR_DATA, false);
        if (hasCellular && !hasOther && !useCellularData) {
            DiagnosticLogger.warn("NET", "仅剩移动网络且未启用移动数据，停止 ZeroTier");
            showToastOnMain(R.string.toast_mobile_data, Toast.LENGTH_LONG);
            stopZeroTier();
            stopSelf();
            return;
        }

        DiagnosticLogger.info("NET", "物理网络变更（" + reason + "）：wifi/other=" + hasOther + ", cellular=" + hasCellular);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            try {
                setUnderlyingNetworks(snapshotNets.toArray(new android.net.Network[0]));
            } catch (Exception e) {
                Log.w(TAG, "setUnderlyingNetworks failed: " + e.getMessage());
            }
        }

        // 网络切换后重建并保护 UDP Socket，确保不会卡死在旧接口/NAT 映射上
        if ("onAvailable".equals(reason)) {
            requestSocketRecovery("物理网络切换/恢复 (" + reason + ")");
        } else if (this.svrSocket != null && !protect(this.svrSocket)) {
            requestSocketRecovery("UDP socket protect 失效");
        }
        ensureUdpThreadAlive();
        wakeBackgroundTasks();
    }

    /**
     * 安全轮换底层 UDP socket 并重新 protect，用于 Wi-Fi 切换 / 休眠唤醒后快速恢复连接。
     */
    void requestSocketRecovery(String reason) {
        long now = System.currentTimeMillis();
        if (now - this.lastSocketRecoveryMs < 1500L) {
            return;
        }
        this.lastSocketRecoveryMs = now;
        synchronized (this) {
            if (this.node == null || this.udpCom == null) {
                return;
            }
            try {
                DatagramSocket oldSocket = this.svrSocket;
                DatagramSocket newSocket = new DatagramSocket(null);
                newSocket.setReuseAddress(true);
                newSocket.setSoTimeout(1000);
                // 优先释放旧端口再尝试绑定 9994，避免端口冲突
                if (oldSocket != null) {
                    try {
                        oldSocket.close();
                    } catch (Exception ignored) {
                    }
                }
                try {
                    newSocket.bind(new InetSocketAddress(9994));
                } catch (BindException e) {
                    newSocket.bind(new InetSocketAddress(0));
                }
                if (!protect(newSocket)) {
                    DiagnosticLogger.warn("UDP", "重建 socket 后 protect 返回 false");
                }
                this.svrSocket = newSocket;
                this.udpCom.updateSocket(newSocket);
                DiagnosticLogger.info("UDP", "已重建并保护 UDP socket（原因：" + reason + "，本地端口=" + newSocket.getLocalPort() + "）");
                ensureUdpThreadAlive();
                wakeBackgroundTasks();
            } catch (Exception e) {
                DiagnosticLogger.warn("UDP", "重建 UDP socket 失败: " + e.getMessage());
            }
        }
    }

    private void ensureUdpThreadAlive() {
        if (this.node == null || this.udpCom == null) {
            return;
        }
        if (this.svrSocket == null || this.svrSocket.isClosed()) {
            return;
        }
        if (this.udpThread != null && this.udpThread.isAlive()) {
            return;
        }
        Log.i(TAG, "UDP communication thread is not running, restarting");
        var thread = new Thread(this.udpCom, "UDP Communication Thread");
        this.udpThread = thread;
        thread.start();
    }

    private Notification buildNotification(String statusText) {
        if (this.notificationManager == null) {
            this.notificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        }
        if (Build.VERSION.SDK_INT >= 26 && this.notificationManager != null) {
            var channel = new NotificationChannel(
                    Constants.CHANNEL_ID,
                    getString(R.string.channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(getString(R.string.channel_description));
            this.notificationManager.createNotificationChannel(channel);
        }
        int pendingIntentFlag = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) {
            pendingIntentFlag |= PendingIntent.FLAG_IMMUTABLE;
        }
        var pendingIntent = PendingIntent.getActivity(this, 0,
                new Intent(this, NetworkListActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                                | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                pendingIntentFlag);
        return new NotificationCompat.Builder(this, Constants.CHANNEL_ID)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOngoing(true)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(statusText)
                .setColor(ContextCompat.getColor(getApplicationContext(), R.color.zerotier_orange))
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        getString(R.string.notification_action_disconnect),
                        PendingIntent.getService(this, 1,
                                new Intent(this, ZeroTierOneService.class).setAction(ACTION_DISCONNECT),
                                pendingIntentFlag))
                .setContentIntent(pendingIntent)
                .build();
    }

    private void startForegroundCompat(Notification notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(ZT_NOTIFICATION_TAG, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(ZT_NOTIFICATION_TAG, notification);
            }
        } catch (Exception e) {
            Log.w(TAG, "startForeground failed: " + e.getMessage());
            if (this.notificationManager != null) {
                try {
                    this.notificationManager.notify(ZT_NOTIFICATION_TAG, notification);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void setConnectionState(int state) {
        if (connectionState == state) {
            return;
        }
        connectionState = state;
        Log.d(TAG, "Connection state changed to " + state);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                ZeroTierTileService.refreshTile(getApplicationContext());
            } catch (Exception ignored) {
            }
        }
    }

    public synchronized void stopZeroTier() {
        this.sessionGeneration.incrementAndGet();
        unregisterWakeupReceiver();
        setConnectionState(STATE_IDLE);
        this.cachedNodeOnline = false;
        this.appliedTunnelFingerprint = null;
        long oldNwid = this.networkId;
        this.networkId = 0L;
        if (oldNwid != 0L) {
            clearVirtualNetworkConfig(oldNwid);
        }

        if (this.svrSocket != null) {
            try {
                this.svrSocket.close();
            } catch (Exception ignored) {
            }
            this.svrSocket = null;
        }
        if (this.udpThread != null && this.udpThread.isAlive()) {
            this.udpThread.interrupt();
            try {
                this.udpThread.join(1000);
            } catch (InterruptedException ignored) {
            }
            this.udpThread = null;
        }
        if (this.tunTapAdapter != null) {
            this.tunTapAdapter.interrupt();
            this.tunTapAdapter = null;
        }
        if (this.vpnThread != null && this.vpnThread.isAlive()) {
            this.vpnThread.interrupt();
            wakeBackgroundTasks();
            try {
                this.vpnThread.join(1000);
            } catch (InterruptedException ignored) {
            }
            this.vpnThread = null;
        }
        if (this.vpnSocket != null) {
            try {
                this.vpnSocket.close();
            } catch (Exception e) {
                Log.e(TAG, "Error closing VPN socket: " + e.getMessage());
            }
            this.vpnSocket = null;
        }
        if (this.node != null) {
            this.eventBus.post(new NodeDestroyedEvent());
            try {
                this.node.close();
            } catch (Exception ignored) {
            }
            this.node = null;
        }
        if (this.eventBus.isRegistered(this)) {
            this.eventBus.unregister(this);
        }
        stopForeground(true);
        if (this.notificationManager != null) {
            this.notificationManager.cancel(ZT_NOTIFICATION_TAG);
        }
        publishSnapshot();
        if (this.mStartID != -1) {
            stopSelfResult(this.mStartID);
        }
    }

    @Override
    public void onDestroy() {
        try {
            unregisterNetworkMonitor();
            unregisterWakeupReceiver();
            stopZeroTier();
            this.startupExecutor.shutdownNow();
        } catch (Exception e) {
            Log.e(TAG, e.toString(), e);
        } finally {
            super.onDestroy();
        }
    }

    @Override
    public void onRevoke() {
        DiagnosticLogger.warn("VPN", "系统撤销了 VPN 权限 (onRevoke)");
        this.lastError = "系统已撤销 VPN 授权，请重新连接并授权";
        stopZeroTier();
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void run() {
        Log.d(TAG, "ZeroTierOne Service Thread Started");
        while (!Thread.interrupted()) {
            try {
                Node currentNode = this.node;
                if (currentNode == null) {
                    break;
                }
                long taskDeadline;
                synchronized (this.backgroundWaitLock) {
                    taskDeadline = this.nextBackgroundTaskDeadline;
                }
                long currentTime = System.currentTimeMillis();
                if (taskDeadline <= currentTime) {
                    long[] newDeadline = {0};
                    var taskResult = currentNode.processBackgroundTasks(currentTime, newDeadline);
                    synchronized (this.backgroundWaitLock) {
                        // 仅在未被外部唤醒清零时更新截止时间
                        if (this.nextBackgroundTaskDeadline == taskDeadline || this.nextBackgroundTaskDeadline <= currentTime) {
                            this.nextBackgroundTaskDeadline = newDeadline[0];
                        }
                    }
                    if (taskResult != ResultCode.RESULT_OK) {
                        this.lastError = "后台任务错误: " + taskResult;
                        DiagnosticLogger.error("CORE", this.lastError);
                        shutdown();
                        break;
                    }
                }
                long waitMs;
                synchronized (this.backgroundWaitLock) {
                    long now = System.currentTimeMillis();
                    waitMs = this.nextBackgroundTaskDeadline > now
                            ? Math.min(this.nextBackgroundTaskDeadline - now, 500L)
                            : 100L;
                    if (waitMs > 0) {
                        this.backgroundWaitLock.wait(waitMs);
                    }
                }
            } catch (InterruptedException ignored) {
                break;
            } catch (Exception e) {
                Log.e(TAG, "Service loop error", e);
            }
        }
        Log.d(TAG, "ZeroTierOne Service Thread Ended");
    }

    @Subscribe(threadMode = ThreadMode.POSTING)
    public void onStopEvent(StopEvent stopEvent) {
        stopZeroTier();
    }

    @Subscribe(threadMode = ThreadMode.POSTING)
    public void onManualDisconnect(ManualDisconnectEvent manualDisconnectEvent) {
        DiagnosticLogger.info("VPN", "用户手动断开连接");
        stopZeroTier();
    }

    @Subscribe(threadMode = ThreadMode.POSTING)
    public void onIsServiceRunningRequest(IsServiceRunningRequestEvent event) {
        this.eventBus.post(new IsServiceRunningReplyEvent(true));
        publishSnapshot();
    }

    public void joinNetwork(long targetNetworkId) {
        Node currentNode = this.node;
        if (currentNode == null) {
            Log.e(TAG, "Can't join network if ZeroTier isn't running");
            return;
        }
        this.networkId = targetNetworkId;
        var result = currentNode.join(targetNetworkId);
        if (result != ResultCode.RESULT_OK) {
            this.lastError = "加入网络失败: " + result;
            DiagnosticLogger.error("NET", this.lastError);
            this.eventBus.post(new ErrorEvent(result));
            publishSnapshot();
            return;
        }
        DiagnosticLogger.info("NET", "已发起加入网络: " + com.zerotier.sdk.util.StringUtils.networkIdToString(targetNetworkId));
        this.eventBus.post(new AfterJoinNetworkEvent());
        wakeBackgroundTasks();
    }

    public void leaveNetwork(long targetNetworkId) {
        Node currentNode = this.node;
        if (currentNode == null) {
            return;
        }
        var result = currentNode.leave(targetNetworkId);
        if (result != ResultCode.RESULT_OK) {
            this.eventBus.post(new ErrorEvent(result));
            return;
        }
        var networkConfigs = currentNode.networkConfigs();
        if (networkConfigs != null && networkConfigs.length != 0) {
            return;
        }
        stopZeroTier();
    }

    @Subscribe(threadMode = ThreadMode.BACKGROUND)
    public void onNetworkListRequest(NetworkListRequestEvent requestNetworkListEvent) {
        Node currentNode = this.node;
        if (currentNode != null) {
            VirtualNetworkConfig[] networks = currentNode.networkConfigs();
            if (networks != null && networks.length > 0) {
                this.eventBus.post(new NetworkListReplyEvent(networks));
            }
        }
        publishSnapshot();
    }

    @Subscribe(threadMode = ThreadMode.BACKGROUND)
    public void onNodeStatusRequest(NodeStatusRequestEvent event) {
        Node currentNode = this.node;
        if (currentNode != null) {
            NodeStatus st = currentNode.status();
            this.cachedNodeOnline = st != null && st.isOnline();
            if (st != null && st.getAddress() != 0) {
                this.cachedNodeId = formatNodeId(st.getAddress());
            }
            this.cachedCoreVersion = StringUtils.toString(currentNode.getVersion());
            this.eventBus.post(new NodeStatusEvent(st, currentNode.getVersion()));
        }
        publishSnapshot();
    }

    @Subscribe(threadMode = ThreadMode.BACKGROUND)
    public void onRequestPeerInfo(PeerInfoRequestEvent event) {
        Node currentNode = this.node;
        if (currentNode == null) {
            this.eventBus.post(new PeerInfoReplyEvent(null));
            return;
        }
        this.eventBus.post(new PeerInfoReplyEvent(currentNode.peers()));
    }

    @Subscribe(threadMode = ThreadMode.BACKGROUND)
    public void onVirtualNetworkConfigRequest(VirtualNetworkConfigRequestEvent event) {
        Node currentNode = this.node;
        if (currentNode == null) {
            this.eventBus.post(new VirtualNetworkConfigReplyEvent(null));
            return;
        }
        var config = currentNode.networkConfig(event.getNetworkId());
        this.eventBus.post(new VirtualNetworkConfigReplyEvent(config));
    }

    @Subscribe(threadMode = ThreadMode.ASYNC)
    public void onNetworkReconfigure(NetworkReconfigureEvent event) {
        boolean isChanged = event.isChanged();
        var network = event.getNetwork();
        var networkConfig = event.getVirtualNetworkConfig();
        VirtualNetworkStatus status = networkConfig.getStatus();

        if (status == VirtualNetworkStatus.NETWORK_STATUS_OK) {
            this.lastError = null;
            boolean needTunnel = isChanged || this.vpnSocket == null;
            if (needTunnel) {
                updateTunnelConfig(network);
            }
        } else {
            // 尚未授权或发生错误时，明确记录状态，不误报已连通
            if (status == VirtualNetworkStatus.NETWORK_STATUS_ACCESS_DENIED) {
                this.lastError = "等待控制器授权（请在 ZTNET / 控制台勾选授权节点 " + (this.cachedNodeId != null ? this.cachedNodeId : "") + "）";
            } else if (status == VirtualNetworkStatus.NETWORK_STATUS_NOT_FOUND) {
                this.lastError = "网络不存在（请检查 16 位 Network ID 及 Planet 配置是否一致）";
            } else if (status == VirtualNetworkStatus.NETWORK_STATUS_PORT_ERROR) {
                this.lastError = "网络端口错误 (PORT_ERROR)";
            } else if (status == VirtualNetworkStatus.NETWORK_STATUS_CLIENT_TOO_OLD) {
                this.lastError = "客户端版本过旧 (CLIENT_TOO_OLD)";
            } else if (status == VirtualNetworkStatus.NETWORK_STATUS_AUTHENTICATION_REQUIRED) {
                this.lastError = "需要认证 (AUTHENTICATION_REQUIRED)";
            }
            if (this.vpnSocket != null) {
                closeTunnelOnly();
            }
            setConnectionState(STATE_CONNECTING);
        }

        this.eventBus.post(new VirtualNetworkConfigChangedEvent(networkConfig));
        publishSnapshot();
    }

    @Subscribe(threadMode = ThreadMode.ASYNC)
    public void onNetworkConfigChangedByUser(NetworkConfigChangedByUserEvent event) {
        Network network = event.getNetwork();
        if (network.getNetworkId() != this.networkId) {
            return;
        }
        updateTunnelConfig(network);
        publishSnapshot();
    }

    @Override
    public void onEvent(Event event) {
        Log.d(TAG, "Event: " + event);
        DiagnosticLogger.info("CORE", "事件: " + event);
        Node currentNode = this.node;
        if (currentNode != null && currentNode.isInited()) {
            NodeStatus st = currentNode.status();
            this.cachedNodeOnline = st != null && st.isOnline();
            if (st != null && st.getAddress() != 0) {
                this.cachedNodeId = formatNodeId(st.getAddress());
            }
            this.cachedCoreVersion = StringUtils.toString(currentNode.getVersion());
            this.eventBus.post(new NodeStatusEvent(st, currentNode.getVersion()));
            publishSnapshot();
        }
    }

    @Override
    public void onTrace(String str) {
        Log.d(TAG, "Trace: " + str);
    }

    @Override
    public int onNetworkConfigurationUpdated(long nwid, VirtualNetworkConfigOperation op, VirtualNetworkConfig config) {
        DiagnosticLogger.info("NET", "网络配置回调 op=" + op + ", status=" + (config != null ? config.getStatus() : "null")
                + ", ips=" + (config != null && config.getAssignedAddresses() != null ? config.getAssignedAddresses().length : 0));
        DatabaseUtils.writeLock.lock();
        try {
            var networkDao = ((ZeroTierApplication) getApplication())
                    .getDaoSession()
                    .getNetworkDao();
            var matchedNetwork = networkDao.queryBuilder()
                    .where(NetworkDao.Properties.NetworkId.eq(nwid))
                    .list();
            if (matchedNetwork.isEmpty()) {
                Log.w(TAG, "Network not found in DB: " + Long.toHexString(nwid));
                return 0;
            }
            var network = matchedNetwork.get(0);
            switch (op) {
                case VIRTUAL_NETWORK_CONFIG_OPERATION_UP:
                    setVirtualNetworkConfigAndUpdateDatabase(network, config);
                    publishSnapshot();
                    break;
                case VIRTUAL_NETWORK_CONFIG_OPERATION_CONFIG_UPDATE:
                    boolean isChanged = setVirtualNetworkConfigAndUpdateDatabase(network, config);
                    this.eventBus.post(new NetworkReconfigureEvent(isChanged, network, config));
                    break;
                case VIRTUAL_NETWORK_CONFIG_OPERATION_DOWN:
                case VIRTUAL_NETWORK_CONFIG_OPERATION_DESTROY:
                    clearVirtualNetworkConfig(nwid);
                    publishSnapshot();
                    break;
            }
            return 0;
        } finally {
            DatabaseUtils.writeLock.unlock();
        }
    }

    private boolean setVirtualNetworkConfigAndUpdateDatabase(Network network, VirtualNetworkConfig virtualNetworkConfig) {
        if ((DatabaseUtils.writeLock instanceof ReentrantReadWriteLock.WriteLock)
                && !((ReentrantReadWriteLock.WriteLock) DatabaseUtils.writeLock).isHeldByCurrentThread()) {
            throw new IllegalStateException("DatabaseUtils.writeLock not held");
        }
        VirtualNetworkConfig oldConfig = getVirtualNetworkConfig(network.getNetworkId());
        setVirtualNetworkConfig(network.getNetworkId(), virtualNetworkConfig);
        var networkName = virtualNetworkConfig.getName();
        if (networkName != null && !networkName.isEmpty()) {
            network.setNetworkName(networkName);
        }
        network.update();
        return !virtualNetworkConfig.equals(oldConfig);
    }

    protected void shutdown() {
        stopZeroTier();
    }

    private void closeTunnelOnly() {
        this.appliedTunnelFingerprint = null;
        if (this.tunTapAdapter != null && this.tunTapAdapter.isRunning()) {
            this.tunTapAdapter.interrupt();
        }
        if (this.vpnSocket != null) {
            try {
                this.vpnSocket.close();
            } catch (Exception ignored) {
            }
            this.vpnSocket = null;
        }
        this.in = null;
        this.out = null;
    }

    private String buildTunnelFingerprint(VirtualNetworkConfig vnc, com.vnimy.zerotier.model.NetworkConfig nc) {
        StringBuilder sb = new StringBuilder();
        sb.append("mtu=").append(vnc.getMtu())
                .append("|v6=").append(this.disableIPv6)
                .append("|def=").append(nc != null && nc.getRouteViaZeroTier())
                .append("|dnsMode=").append(nc != null ? nc.getDnsMode() : 0);
        if (vnc.getAssignedAddresses() != null) {
            for (var a : vnc.getAssignedAddresses()) {
                if (a != null && a.getAddress() != null) {
                    sb.append("|ip=").append(a.getAddress().getHostAddress()).append('/').append(a.getPort());
                }
            }
        }
        if (vnc.getRoutes() != null) {
            for (var r : vnc.getRoutes()) {
                if (r != null && r.getTarget() != null && r.getTarget().getAddress() != null) {
                    sb.append("|rt=").append(r.getTarget().getAddress().getHostAddress())
                            .append('/').append(r.getTarget().getPort());
                    if (r.getVia() != null && r.getVia().getAddress() != null) {
                        sb.append('>').append(r.getVia().getAddress().getHostAddress());
                    }
                }
            }
        }
        return sb.toString();
    }

    private synchronized boolean updateTunnelConfig(Network network) {
        long targetNwid = network.getNetworkId();
        var networkConfig = network.getNetworkConfig();
        var virtualNetworkConfig = getVirtualNetworkConfig(targetNwid);
        if (virtualNetworkConfig == null || this.tunTapAdapter == null || this.node == null) {
            return false;
        }
        if (virtualNetworkConfig.getStatus() != VirtualNetworkStatus.NETWORK_STATUS_OK) {
            DiagnosticLogger.info("TUN", "网络尚未处于 OK 状态（" + virtualNetworkConfig.getStatus() + "），暂不创建 TUN");
            return false;
        }
        var assignedAddresses = virtualNetworkConfig.getAssignedAddresses();
        if (assignedAddresses == null || assignedAddresses.length == 0) {
            DiagnosticLogger.warn("TUN", "网络状态为 OK 但尚未分配虚拟 IP，等待控制器分配后再建 TUN");
            this.lastError = "已授权，但控制器尚未分配虚拟 IP";
            setConnectionState(STATE_CONNECTING);
            return false;
        }

        // 若 TUN 已建立且有效配置指纹未变，跳过重复重建，避免串流短时抖动
        String fingerprint = buildTunnelFingerprint(virtualNetworkConfig, networkConfig);
        if (this.vpnSocket != null && fingerprint.equals(this.appliedTunnelFingerprint)) {
            Log.d(TAG, "TUN config unchanged, skipping rebuild");
            return true;
        }

        // 重启 TUN TAP
        if (this.tunTapAdapter.isRunning()) {
            this.tunTapAdapter.interrupt();
        }
        this.tunTapAdapter.clearRouteMap();

        if (this.vpnSocket != null) {
            try {
                this.vpnSocket.close();
            } catch (Exception e) {
                Log.e(TAG, "Error closing VPN socket: " + e.getMessage());
            }
            this.vpnSocket = null;
            this.in = null;
            this.out = null;
        }

        DiagnosticLogger.info("TUN", "正在配置 VpnService.Builder，分配地址数=" + assignedAddresses.length);
        var builder = new VpnService.Builder();
        boolean isRouteViaZeroTier = networkConfig != null && networkConfig.getRouteViaZeroTier();
        int addedAddressCount = 0;

        for (var vpnAddress : assignedAddresses) {
            byte[] rawAddress = vpnAddress.getAddress().getAddress();
            if (!this.disableIPv6 || !(vpnAddress.getAddress() instanceof Inet6Address)) {
                var address = vpnAddress.getAddress();
                var prefixLen = vpnAddress.getPort();
                var route = InetAddressUtils.addressToRoute(address, prefixLen);
                if (route == null) {
                    continue;
                }

                long multicastGroup;
                long multicastAdi;
                if (rawAddress.length == 4) {
                    multicastGroup = InetAddressUtils.BROADCAST_MAC_ADDRESS;
                    multicastAdi = ByteBuffer.wrap(rawAddress).getInt();
                } else {
                    multicastGroup = ByteBuffer.wrap(new byte[]{
                                    0, 0, 0x33, 0x33, (byte) 0xFF, rawAddress[13], rawAddress[14], rawAddress[15]})
                            .getLong();
                    multicastAdi = 0;
                }

                this.node.multicastSubscribe(targetNwid, multicastGroup, multicastAdi);
                builder.addAddress(address, prefixLen);
                builder.addRoute(route, prefixLen);
                this.tunTapAdapter.addRouteAndNetwork(new Route(route, prefixLen), targetNwid);
                addedAddressCount++;
            }
        }

        if (addedAddressCount == 0) {
            this.lastError = "未找到可用的虚拟 IP（若仅分配了 IPv6，请检查是否禁用了 IPv6）";
            DiagnosticLogger.warn("TUN", this.lastError);
            setConnectionState(STATE_CONNECTING);
            return false;
        }

        // 默认仅添加 ZeroTier 授权的虚拟网段路由；仅在用户显式勾选全局路由时才接管 0.0.0.0/0 或 ::/0
        try {
            var v4Loopback = InetAddress.getByName("0.0.0.0");
            var v6Loopback = InetAddress.getByName("::");
            if (virtualNetworkConfig.getRoutes() != null && virtualNetworkConfig.getRoutes().length > 0) {
                for (var routeConfig : virtualNetworkConfig.getRoutes()) {
                    var target = routeConfig.getTarget();
                    var via = routeConfig.getVia();
                    var targetAddress = target.getAddress();
                    var targetPrefix = target.getPort();
                    var viaAddress = InetAddressUtils.addressToRoute(targetAddress, targetPrefix);

                    boolean isIPv6Route = (targetAddress instanceof Inet6Address) || (viaAddress instanceof Inet6Address);
                    boolean isDisabledV6Route = this.disableIPv6 && isIPv6Route;
                    boolean isDefaultRoute = viaAddress != null && (viaAddress.equals(v4Loopback) || viaAddress.equals(v6Loopback));
                    boolean shouldRouteToZerotier = viaAddress != null && (isRouteViaZeroTier || !isDefaultRoute);
                    if (!isDisabledV6Route && shouldRouteToZerotier) {
                        builder.addRoute(viaAddress, targetPrefix);
                        Route route = new Route(viaAddress, targetPrefix);
                        if (via != null) {
                            route.setGateway(via.getAddress());
                        }
                        this.tunTapAdapter.addRouteAndNetwork(route, targetNwid);
                    }
                }
            }
            builder.addRoute(InetAddress.getByName("224.0.0.0"), 4);
        } catch (Exception e) {
            this.lastError = "配置路由失败: " + e.getLocalizedMessage();
            DiagnosticLogger.error("TUN", this.lastError);
            this.eventBus.post(new VPNErrorEvent(this.lastError));
            setConnectionState(STATE_IDLE);
            return false;
        }

        if (Build.VERSION.SDK_INT >= 29) {
            builder.setMetered(false);
        }
        addDNSServers(builder, network);

        int mtu = virtualNetworkConfig.getMtu();
        if (mtu <= 0) {
            mtu = 2800;
        }
        builder.setMtu(mtu);
        builder.setSession(Constants.VPN_SESSION_NAME);

        // 仅在目标应用已安装时调用 addDisallowedApplication，避免 Portal 上无 Google Play 引发异常日志
        if (!isRouteViaZeroTier && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            for (var app : DISALLOWED_APPS) {
                if (isPackageInstalled(app)) {
                    try {
                        builder.addDisallowedApplication(app);
                    } catch (Exception e3) {
                        Log.w(TAG, "Cannot disallow app " + app, e3);
                    }
                }
            }
        }

        try {
            this.vpnSocket = builder.establish();
        } catch (Exception e) {
            this.lastError = "建立 TUN 接口失败: " + e.getClass().getSimpleName() + ": " + e.getMessage();
            DiagnosticLogger.error("TUN", this.lastError);
            this.eventBus.post(new VPNErrorEvent(this.lastError));
            setConnectionState(STATE_IDLE);
            return false;
        }

        if (this.vpnSocket == null) {
            this.lastError = getString(R.string.toast_vpn_application_not_prepared);
            DiagnosticLogger.error("TUN", "VpnService.Builder.establish() 返回 null（未授予系统 VPN 权限或被撤销）");
            this.eventBus.post(new VPNErrorEvent(this.lastError));
            setConnectionState(STATE_IDLE);
            return false;
        }

        this.in = new FileInputStream(this.vpnSocket.getFileDescriptor());
        this.out = new FileOutputStream(this.vpnSocket.getFileDescriptor());
        this.tunTapAdapter.setVpnSocket(this.vpnSocket);
        this.tunTapAdapter.setFileStreams(this.in, this.out);
        this.tunTapAdapter.startThreads();

        String networkName = network.getNetworkName();
        if (networkName == null || networkName.trim().isEmpty()) {
            networkName = com.zerotier.sdk.util.StringUtils.networkIdToString(targetNwid);
        }
        startForegroundCompat(buildNotification(getString(R.string.notification_text_connected, networkName)));
        this.appliedTunnelFingerprint = fingerprint;
        this.lastError = null;
        setConnectionState(STATE_CONNECTED);
        DiagnosticLogger.info("TUN", "TUN 隧道建立成功（MTU=" + mtu + ", 全局路由=" + isRouteViaZeroTier + "）");
        publishSnapshot();
        return true;
    }

    private boolean isPackageInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void addDNSServers(VpnService.Builder builder, Network network) {
        var networkConfig = network.getNetworkConfig();
        if (networkConfig == null) {
            return;
        }
        var virtualNetworkConfig = getVirtualNetworkConfig(network.getNetworkId());
        var dnsMode = DNSMode.fromInt(networkConfig.getDnsMode());

        switch (dnsMode) {
            case NETWORK_DNS:
                if (virtualNetworkConfig == null || virtualNetworkConfig.getDns() == null) {
                    return;
                }
                String domain = virtualNetworkConfig.getDns().getDomain();
                if (domain != null && !domain.isEmpty()) {
                    builder.addSearchDomain(domain);
                }
                for (var inetSocketAddress : virtualNetworkConfig.getDns().getServers()) {
                    InetAddress address = inetSocketAddress.getAddress();
                    if (address instanceof Inet4Address) {
                        builder.addDnsServer(address);
                    } else if ((address instanceof Inet6Address) && !this.disableIPv6) {
                        builder.addDnsServer(address);
                    }
                }
                break;
            case CUSTOM_DNS:
                for (var dnsServer : networkConfig.getDnsServers()) {
                    try {
                        InetAddress byName = InetAddress.getByName(dnsServer.getNameserver());
                        if (byName instanceof Inet4Address) {
                            builder.addDnsServer(byName);
                        } else if ((byName instanceof Inet6Address) && !this.disableIPv6) {
                            builder.addDnsServer(byName);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Exception parsing DNS server: " + e.getMessage());
                    }
                }
                break;
            case NO_DNS:
            default:
                break;
        }
    }

    private void publishSnapshot() {
        long activeNwid = this.networkId;
        VirtualNetworkConfig vnc = activeNwid != 0 ? getVirtualNetworkConfig(activeNwid) : null;
        List<String> ips = new ArrayList<>();
        List<String> routes = new ArrayList<>();
        if (vnc != null) {
            if (vnc.getAssignedAddresses() != null) {
                for (var addr : vnc.getAssignedAddresses()) {
                    if (addr != null && addr.getAddress() != null) {
                        if (this.disableIPv6 && addr.getAddress() instanceof Inet6Address) {
                            continue;
                        }
                        ips.add(addr.getAddress().getHostAddress() + "/" + addr.getPort());
                    }
                }
            }
            if (vnc.getRoutes() != null) {
                for (var r : vnc.getRoutes()) {
                    if (r != null && r.getTarget() != null && r.getTarget().getAddress() != null) {
                        String s = r.getTarget().getAddress().getHostAddress() + "/" + r.getTarget().getPort();
                        if (r.getVia() != null && r.getVia().getAddress() != null) {
                            s += " -> " + r.getVia().getAddress().getHostAddress();
                        }
                        routes.add(s);
                    }
                }
            }
        }
        String nodeId = this.cachedNodeId;
        if (nodeId == null) {
            nodeId = DataStore.readPersistedNodeId(this);
        }
        ServiceSnapshot snap = new ServiceSnapshot(
                connectionState,
                activeNwid,
                nodeId,
                this.cachedNodeOnline,
                this.cachedCoreVersion,
                vnc != null ? vnc.getStatus() : null,
                vnc != null ? vnc.getName() : null,
                this.vpnSocket != null,
                ips,
                routes,
                this.lastError,
                System.currentTimeMillis()
        );
        latestSnapshot = snap;
        this.eventBus.post(snap);
    }

    @Subscribe
    public void onOrbitMoonEvent(OrbitMoonEvent event) {
        if (this.node == null || event.getMoonOrbits() == null) {
            return;
        }
        for (MoonOrbit moonOrbit : event.getMoonOrbits()) {
            DiagnosticLogger.info("MOON", "入轨 Moon: " + Long.toHexString(moonOrbit.getMoonWorldId()));
            this.orbitNetwork(moonOrbit.getMoonWorldId(), moonOrbit.getMoonSeed());
        }
    }

    public void orbitNetwork(Long moonWorldId, Long moonSeed) {
        Node currentNode = this.node;
        if (currentNode == null) {
            return;
        }
        ResultCode result = currentNode.orbit(moonWorldId, moonSeed);
        if (result != ResultCode.RESULT_OK) {
            DiagnosticLogger.warn("MOON", "入轨失败 " + Long.toHexString(moonWorldId) + ": " + result);
            this.eventBus.post(new ErrorEvent(result));
        }
    }

    public class ZeroTierBinder extends Binder {
        public ZeroTierOneService getService() {
            return ZeroTierOneService.this;
        }
    }
}
