package com.vnimy.zerotier.ui;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.VpnService;
import android.os.Bundle;
import android.os.IBinder;
import android.preference.PreferenceManager;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;

import com.zerotier.sdk.NodeStatus;
import com.zerotier.sdk.Version;
import com.zerotier.sdk.VirtualNetworkStatus;

import com.vnimy.zerotier.BuildConfig;
import com.vnimy.zerotier.R;
import com.vnimy.zerotier.ZeroTierApplication;
import com.vnimy.zerotier.events.AfterJoinNetworkEvent;
import com.vnimy.zerotier.events.IsServiceRunningReplyEvent;
import com.vnimy.zerotier.events.IsServiceRunningRequestEvent;
import com.vnimy.zerotier.events.NetworkListReplyEvent;
import com.vnimy.zerotier.events.NetworkListRequestEvent;
import com.vnimy.zerotier.events.NodeDestroyedEvent;
import com.vnimy.zerotier.events.NodeIDEvent;
import com.vnimy.zerotier.events.NodeStatusEvent;
import com.vnimy.zerotier.events.NodeStatusRequestEvent;
import com.vnimy.zerotier.events.OrbitMoonEvent;
import com.vnimy.zerotier.events.ServiceSnapshot;
import com.vnimy.zerotier.events.StopEvent;
import com.vnimy.zerotier.events.VPNErrorEvent;
import com.vnimy.zerotier.events.VirtualNetworkConfigChangedEvent;
import com.vnimy.zerotier.model.AppNode;
import com.vnimy.zerotier.model.AssignedAddress;
import com.vnimy.zerotier.model.AssignedAddressDao;
import com.vnimy.zerotier.model.DaoSession;
import com.vnimy.zerotier.model.MoonOrbit;
import com.vnimy.zerotier.model.Network;
import com.vnimy.zerotier.model.NetworkConfig;
import com.vnimy.zerotier.model.NetworkConfigDao;
import com.vnimy.zerotier.model.NetworkDao;
import com.vnimy.zerotier.service.DataStore;
import com.vnimy.zerotier.service.PlanetSyncManager;
import com.vnimy.zerotier.service.ZeroTierOneService;
import com.vnimy.zerotier.ui.view.NetworkDetailActivity;
import com.vnimy.zerotier.ui.viewmodel.NetworkListModel;
import com.vnimy.zerotier.util.Constants;
import com.vnimy.zerotier.util.DatabaseUtils;
import com.vnimy.zerotier.util.DiagnosticLogger;
import com.vnimy.zerotier.util.NetworkIdUtils;
import com.vnimy.zerotier.util.NetworkInfoUtils;
import com.vnimy.zerotier.util.PlanetSyncer;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PS Portal 主界面 Fragment：
 * - 固定顶部按钮直达 Planet 设置 / Peers / Moon / 诊断日志 / 设置（无 PopupWindow / OverflowMenu）
 * - 主界面直接输入 16 位 Network ID 加入/连接网络
 * - 真实展示 Node ID、Planet 模式、VPN 授权、控制器授权、连接状态、虚拟 IP 与错误信息
 * - 使用窗口内嵌确认面板替代 PopupMenu 与 AlertDialog
 *
 * Modified for PS Portal edition (2027-01-01).
 */
public class NetworkListFragment extends Fragment {
    public static final String NETWORK_ID_MESSAGE = "com.zerotier.one.network-id";
    public static final String TAG = "NetworkListFragment";

    private final EventBus eventBus = EventBus.getDefault();
    private final List<Network> mNetworks = new ArrayList<>();
    private boolean mIsBound = false;
    private ZeroTierOneService mBoundService;
    private NetworkListModel viewModel;

    private RecyclerView recyclerView;
    private RecyclerViewAdapter recyclerViewAdapter;
    private View emptyView;

    private TextView badgePlanetMode;
    private TextView tvConnectionBadge;
    private TextView nodeIdView;
    private TextView nodeStatusView;
    private TextView nodeClientVersionView;
    private TextView tvPlanetSummary;
    private TextView tvActiveNetwork;
    private TextView tvAuthTunnelStatus;
    private TextView tvAssignedIps;
    private TextView tvErrorBanner;
    private TextView tvNetworkCount;
    private EditText etQuickNetworkId;

    private View deleteConfirmOverlay;
    private TextView tvDeleteConfirmTitle;
    private Button btnDeleteConfirm;
    private Button btnDeleteCancel;
    private Network pendingDeleteNetwork;

    private boolean waitingForVpnAuth = false;
    private String localUiError = null;
    private ServiceSnapshot currentSnapshot = ServiceSnapshot.idle(null, null);

    private ActivityResultLauncher<Intent> vpnAuthLauncher;

    private final ServiceConnection mConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName componentName, IBinder iBinder) {
            NetworkListFragment.this.mBoundService = ((ZeroTierOneService.ZeroTierBinder) iBinder).getService();
        }

        @Override
        public void onServiceDisconnected(ComponentName componentName) {
            NetworkListFragment.this.mBoundService = null;
            NetworkListFragment.this.setIsBound(false);
        }
    };

    private final RecyclerView.AdapterDataObserver checkIfEmptyObserver = new RecyclerView.AdapterDataObserver() {
        @Override
        public void onChanged() {
            updateEmptyState();
        }

        @Override
        public void onItemRangeInserted(int positionStart, int itemCount) {
            updateEmptyState();
        }

        @Override
        public void onItemRangeRemoved(int positionStart, int itemCount) {
            updateEmptyState();
        }
    };

    public synchronized void setIsBound(boolean z) {
        this.mIsBound = z;
    }

    public synchronized boolean isBound() {
        return this.mIsBound;
    }

    private void doBindService() {
        if (!isBound() && getActivity() != null) {
            if (requireActivity().bindService(
                    new Intent(getActivity(), ZeroTierOneService.class),
                    this.mConnection,
                    Context.BIND_NOT_FOREGROUND | Context.BIND_DEBUG_UNBIND)) {
                setIsBound(true);
            }
        }
    }

    private void doUnbindService() {
        if (isBound() && getActivity() != null) {
            try {
                requireActivity().unbindService(this.mConnection);
            } catch (Exception e) {
                Log.w(TAG, "unbindService ignored: " + e.getMessage());
            } finally {
                setIsBound(false);
            }
        }
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        this.vpnAuthLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                activityResult -> {
                    this.waitingForVpnAuth = false;
                    int result = activityResult.getResultCode();
                    DiagnosticLogger.info("VPN", "系统 VPN 授权返回 resultCode=" + result);
                    if (result == Activity.RESULT_OK) {
                        this.localUiError = null;
                        long targetNwid = this.viewModel.getNetworkId();
                        if (targetNwid != 0L) {
                            startServiceForNetwork(targetNwid);
                        }
                    } else {
                        this.localUiError = "用户取消或系统拒绝了 VPN 授权，未建立连接";
                        this.viewModel.doChangeConnectNetwork(null);
                        Toast.makeText(requireContext(), this.localUiError, Toast.LENGTH_LONG).show();
                    }
                    refreshDashboardUi();
                    updateNetworkListAndNotify();
                });
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(false);
        this.viewModel = new ViewModelProvider(requireActivity()).get(NetworkListModel.class);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_network_list, container, false);

        this.badgePlanetMode = view.findViewById(R.id.badge_planet_mode);
        this.tvConnectionBadge = view.findViewById(R.id.tv_connection_badge);
        this.nodeIdView = view.findViewById(R.id.node_id);
        this.nodeStatusView = view.findViewById(R.id.node_status);
        this.nodeClientVersionView = view.findViewById(R.id.client_version);
        this.tvPlanetSummary = view.findViewById(R.id.tv_planet_summary);
        this.tvActiveNetwork = view.findViewById(R.id.tv_active_network);
        this.tvAuthTunnelStatus = view.findViewById(R.id.tv_auth_tunnel_status);
        this.tvAssignedIps = view.findViewById(R.id.tv_assigned_ips);
        this.tvErrorBanner = view.findViewById(R.id.tv_error_banner);
        this.tvNetworkCount = view.findViewById(R.id.tv_network_count);
        this.etQuickNetworkId = view.findViewById(R.id.et_quick_network_id);

        TextView appVersionView = view.findViewById(R.id.app_version);
        appVersionView.setText("ZeroTier Portal v" + BuildConfig.VERSION_NAME + "  ·  arm64-v8a");

        // 顶部固定导航按钮（无任何 PopupWindow）
        view.findViewById(R.id.btn_nav_planet).setOnClickListener(v ->
                startActivity(new Intent(requireActivity(), PlanetSettingsActivity.class)));
        view.findViewById(R.id.btn_nav_peers).setOnClickListener(v ->
                startActivity(new Intent(requireActivity(), PeerListActivity.class)));
        view.findViewById(R.id.btn_nav_moon).setOnClickListener(v ->
                startActivity(new Intent(requireActivity(), MoonOrbitActivity.class)));
        view.findViewById(R.id.btn_nav_diagnostics).setOnClickListener(v ->
                startActivity(new Intent(requireActivity(), DiagnosticsActivity.class)));
        view.findViewById(R.id.btn_nav_settings).setOnClickListener(v ->
                startActivity(new Intent(requireActivity(), PrefsActivity.class)));

        // 快速添加 / 连接按钮
        view.findViewById(R.id.btn_quick_add_connect).setOnClickListener(v -> handleQuickAdd(true));
        view.findViewById(R.id.btn_quick_add_only).setOnClickListener(v -> handleQuickAdd(false));
        view.findViewById(R.id.btn_advanced_join).setOnClickListener(v ->
                startActivity(new Intent(requireActivity(), JoinNetworkActivity.class)));

        // 列表初始化
        this.emptyView = view.findViewById(R.id.no_data);
        this.recyclerView = view.findViewById(R.id.joined_networks_list);
        this.recyclerViewAdapter = new RecyclerViewAdapter(this.mNetworks);
        this.recyclerViewAdapter.registerAdapterDataObserver(checkIfEmptyObserver);
        this.recyclerView.setAdapter(this.recyclerViewAdapter);

        // 内嵌删除确认浮层（不使用 AlertDialog）
        this.deleteConfirmOverlay = view.findViewById(R.id.delete_confirm_overlay);
        this.tvDeleteConfirmTitle = view.findViewById(R.id.tv_delete_confirm_title);
        this.btnDeleteCancel = view.findViewById(R.id.btn_delete_cancel);
        this.btnDeleteConfirm = view.findViewById(R.id.btn_delete_confirm);
        this.btnDeleteCancel.setOnClickListener(v -> hideDeleteOverlay());
        this.btnDeleteConfirm.setOnClickListener(v -> confirmDeletePendingNetwork());

        this.viewModel.getConnectNetworkId().observe(getViewLifecycleOwner(), nwid -> {
            if (this.recyclerViewAdapter != null) {
                this.recyclerViewAdapter.notifyDataSetChanged();
            }
        });

        updateNetworkListAndNotify();
        refreshDashboardUi();
        return view;
    }

    public boolean handleBackPress() {
        if (this.deleteConfirmOverlay != null && this.deleteConfirmOverlay.getVisibility() == View.VISIBLE) {
            hideDeleteOverlay();
            return true;
        }
        return false;
    }

    @Override
    public void onStart() {
        super.onStart();
        this.eventBus.post(new NetworkListRequestEvent());
        this.eventBus.post(new NodeStatusRequestEvent());
        this.eventBus.post(new IsServiceRunningRequestEvent());
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!this.eventBus.isRegistered(this)) {
            this.eventBus.register(this);
        }
        this.currentSnapshot = ZeroTierOneService.getLatestSnapshot();
        if (ZeroTierOneService.getConnectionState() == ZeroTierOneService.STATE_IDLE) {
            this.viewModel.doChangeConnectNetwork(null);
        } else if (this.currentSnapshot.activeNetworkId != 0L) {
            this.viewModel.doChangeConnectNetwork(this.currentSnapshot.activeNetworkId);
        }
        this.eventBus.post(new IsServiceRunningRequestEvent());
        this.eventBus.post(new NetworkListRequestEvent());
        this.eventBus.post(new NodeStatusRequestEvent());

        updateNetworkListAndNotify();
        refreshDashboardUi();
        consumeTileConnectRequest();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (this.eventBus.isRegistered(this)) {
            this.eventBus.unregister(this);
        }
    }

    @Override
    public void onStop() {
        super.onStop();
        doUnbindService();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        doUnbindService();
    }

    private void handleQuickAdd(boolean connectImmediately) {
        String raw = this.etQuickNetworkId.getText().toString()
                .replaceAll("[\\s\\-:]", "").trim().toLowerCase(Locale.US);
        if (!raw.matches("[0-9a-f]{16}")) {
            this.localUiError = "请输入正确的 16 位十六进制 Network ID";
            Toast.makeText(requireContext(), this.localUiError, Toast.LENGTH_SHORT).show();
            refreshDashboardUi();
            return;
        }
        this.localUiError = null;
        long nwid = NetworkIdUtils.hexStringToLong(raw);
        Network target = ensureNetworkSaved(nwid, raw);
        this.etQuickNetworkId.setText("");
        updateNetworkListAndNotify();

        if (connectImmediately && target != null) {
            connectToNetwork(target);
        } else {
            Toast.makeText(requireContext(), "已添加网络 " + raw, Toast.LENGTH_SHORT).show();
            refreshDashboardUi();
        }
    }

    private Network ensureNetworkSaved(long nwid, String nwidStr) {
        DatabaseUtils.writeLock.lock();
        try {
            DaoSession daoSession = ((ZeroTierApplication) requireActivity().getApplication()).getDaoSession();
            NetworkDao networkDao = daoSession.getNetworkDao();
            List<Network> existing = networkDao.queryBuilder()
                    .where(NetworkDao.Properties.NetworkId.eq(nwid))
                    .build().forCurrentThread().list();
            if (!existing.isEmpty()) {
                return existing.get(0);
            }
            // 默认仅使用 ZeroTier 授权网段路由，不接管全局流量，不接管 DNS
            NetworkConfig config = new NetworkConfig();
            config.setId(nwid);
            config.setRouteViaZeroTier(false);
            config.setDnsMode(0);
            config.setUseCustomDNS(false);
            daoSession.getNetworkConfigDao().insertOrReplace(config);

            Network network = new Network();
            network.setNetworkId(nwid);
            network.setNetworkIdStr(nwidStr);
            network.setNetworkConfigId(nwid);
            networkDao.insert(network);
            DiagnosticLogger.info("NET", "已保存新网络: " + nwidStr + "（默认仅虚拟网段路由，无全局接管）");
            return network;
        } finally {
            DatabaseUtils.writeLock.unlock();
        }
    }

    private void connectToNetwork(Network selectedNetwork) {
        Context context = requireContext();
        var conn = NetworkInfoUtils.getNetworkInfoCurrentConnection(context);
        boolean useCellularData = PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(Constants.PREF_NETWORK_USE_CELLULAR_DATA, false);
        if (conn == NetworkInfoUtils.CurrentConnection.CONNECTION_NONE) {
            this.localUiError = getString(R.string.toast_no_network);
            Toast.makeText(context, this.localUiError, Toast.LENGTH_SHORT).show();
            refreshDashboardUi();
            return;
        }
        if (conn == NetworkInfoUtils.CurrentConnection.CONNECTION_MOBILE && !useCellularData) {
            this.localUiError = getString(R.string.toast_mobile_data);
            Toast.makeText(context, this.localUiError, Toast.LENGTH_LONG).show();
            refreshDashboardUi();
            return;
        }

        // 先断开旧连接（若正在连接其他网络）
        if (ZeroTierOneService.getConnectionState() != ZeroTierOneService.STATE_IDLE) {
            stopZeroTierService();
        }

        // 更新最近激活网络标记
        DatabaseUtils.writeLock.lock();
        try {
            for (Network n : this.mNetworks) {
                n.setLastActivated(n.getNetworkId().equals(selectedNetwork.getNetworkId()));
                n.update();
            }
        } finally {
            DatabaseUtils.writeLock.unlock();
        }

        this.localUiError = null;
        requestVpnAuthAndStart(selectedNetwork.getNetworkId());
    }

    private void disconnectNetwork() {
        this.waitingForVpnAuth = false;
        this.localUiError = null;
        stopZeroTierService();
        this.viewModel.doChangeConnectNetwork(null);
        this.currentSnapshot = ZeroTierOneService.getLatestSnapshot();
        refreshDashboardUi();
        updateNetworkListAndNotify();
    }

    private void requestVpnAuthAndStart(long networkId) {
        Intent prepare;
        try {
            prepare = VpnService.prepare(requireActivity());
        } catch (Exception e) {
            this.localUiError = "调用 VpnService.prepare 失败: " + e.getClass().getSimpleName() + ": " + e.getMessage();
            DiagnosticLogger.error("VPN", this.localUiError);
            Toast.makeText(requireContext(), this.localUiError, Toast.LENGTH_LONG).show();
            refreshDashboardUi();
            return;
        }
        if (prepare != null) {
            this.waitingForVpnAuth = true;
            this.viewModel.setNetworkId(networkId);
            DiagnosticLogger.info("VPN", "拉起系统 VPN 授权界面 (VpnDialogs)");
            refreshDashboardUi();
            try {
                this.vpnAuthLauncher.launch(prepare);
            } catch (Exception e) {
                this.waitingForVpnAuth = false;
                this.localUiError = "系统 VPN 授权弹窗启动失败: " + e.getClass().getSimpleName() + ": " + e.getMessage();
                DiagnosticLogger.error("VPN", this.localUiError);
                Toast.makeText(requireContext(), this.localUiError, Toast.LENGTH_LONG).show();
                refreshDashboardUi();
            }
            return;
        }
        DiagnosticLogger.info("VPN", "系统 VPN 已授权，直接启动服务");
        startServiceForNetwork(networkId);
    }

    private void startServiceForNetwork(long networkId) {
        this.viewModel.doChangeConnectNetwork(networkId);
        Intent intent = new Intent(requireActivity(), ZeroTierOneService.class);
        intent.putExtra(ZeroTierOneService.ZT1_NETWORK_ID, networkId);
        doBindService();
        requireActivity().startService(intent);
        refreshDashboardUi();
        updateNetworkListAndNotify();
    }

    private void stopZeroTierService() {
        if (this.mBoundService != null) {
            this.mBoundService.stopZeroTier();
        }
        this.eventBus.post(new StopEvent());
        Intent intent = new Intent(requireActivity(), ZeroTierOneService.class);
        requireActivity().stopService(intent);
        doUnbindService();
    }

    private void consumeTileConnectRequest() {
        var preferences = PreferenceManager.getDefaultSharedPreferences(requireContext());
        long requestedAt = preferences.getLong(Constants.PREF_TILE_CONNECT_REQUESTED_AT, 0L);
        if (requestedAt <= 0) {
            return;
        }
        long nwid = preferences.getLong(Constants.PREF_TILE_CONNECT_NETWORK_ID, 0L);
        preferences.edit()
                .remove(Constants.PREF_TILE_CONNECT_REQUESTED_AT)
                .remove(Constants.PREF_TILE_CONNECT_NETWORK_ID)
                .apply();
        if (nwid == 0 || System.currentTimeMillis() - requestedAt > 15_000L) {
            return;
        }
        if (ZeroTierOneService.getConnectionState() != ZeroTierOneService.STATE_IDLE) {
            return;
        }
        requestVpnAuthAndStart(nwid);
    }

    private void showDeleteOverlay(Network network) {
        this.pendingDeleteNetwork = network;
        this.tvDeleteConfirmTitle.setText("确认删除网络 " + network.getNetworkIdStr() + "？");
        this.deleteConfirmOverlay.setVisibility(View.VISIBLE);
        this.btnDeleteCancel.requestFocus();
    }

    private void hideDeleteOverlay() {
        this.pendingDeleteNetwork = null;
        this.deleteConfirmOverlay.setVisibility(View.GONE);
    }

    private void confirmDeletePendingNetwork() {
        Network target = this.pendingDeleteNetwork;
        hideDeleteOverlay();
        if (target == null) {
            return;
        }
        Long connectedNwid = this.viewModel.getConnectNetworkId().getValue();
        if (target.getNetworkId().equals(connectedNwid)
                || (this.currentSnapshot != null && target.getNetworkId().equals(this.currentSnapshot.activeNetworkId))) {
            disconnectNetwork();
        }
        DatabaseUtils.writeLock.lock();
        try {
            DaoSession daoSession = ((ZeroTierApplication) requireActivity().getApplication()).getDaoSession();
            AssignedAddressDao assignedAddressDao = daoSession.getAssignedAddressDao();
            NetworkConfigDao networkConfigDao = daoSession.getNetworkConfigDao();
            NetworkDao networkDao = daoSession.getNetworkDao();
            NetworkConfig networkConfig = target.getNetworkConfig();
            if (networkConfig != null) {
                List<AssignedAddress> assignedAddresses = networkConfig.getAssignedAddresses();
                if (assignedAddresses != null) {
                    for (AssignedAddress addr : assignedAddresses) {
                        assignedAddressDao.delete(addr);
                    }
                }
                networkConfigDao.delete(networkConfig);
            }
            networkDao.delete(target);
            daoSession.clear();
        } finally {
            DatabaseUtils.writeLock.unlock();
        }
        DiagnosticLogger.info("NET", "已删除网络: " + target.getNetworkIdStr());
        updateNetworkListAndNotify();
        refreshDashboardUi();
    }

    private List<Network> getNetworkList() {
        DatabaseUtils.readLock.lock();
        try {
            DaoSession daoSession = ((ZeroTierApplication) requireActivity().getApplication()).getDaoSession();
            daoSession.clear();
            return daoSession.getNetworkDao().queryBuilder()
                    .orderAsc(NetworkDao.Properties.NetworkId)
                    .build().forCurrentThread().list();
        } finally {
            DatabaseUtils.readLock.unlock();
        }
    }

    private void updateNetworkListAndNotify() {
        List<Network> list = getNetworkList();
        this.mNetworks.clear();
        if (list != null) {
            this.mNetworks.addAll(list);
        }
        if (this.recyclerViewAdapter != null) {
            this.recyclerViewAdapter.notifyDataSetChanged();
        }
        updateEmptyState();
    }

    private void updateEmptyState() {
        if (this.emptyView != null && this.recyclerView != null && this.recyclerViewAdapter != null) {
            int count = this.recyclerViewAdapter.getItemCount();
            this.emptyView.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
            this.recyclerView.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
            if (this.tvNetworkCount != null) {
                this.tvNetworkCount.setText(count + " 个网络");
            }
        }
    }

    private String resolveNodeIdDisplay() {
        if (this.currentSnapshot != null && this.currentSnapshot.nodeId != null && !this.currentSnapshot.nodeId.isEmpty()) {
            return this.currentSnapshot.nodeId;
        }
        String fromDisk = DataStore.readPersistedNodeId(requireContext());
        if (fromDisk != null) {
            return fromDisk;
        }
        List<AppNode> list = ((ZeroTierApplication) requireActivity().getApplication())
                .getDaoSession().getAppNodeDao().queryBuilder().build().forCurrentThread().list();
        if (!list.isEmpty() && list.get(0).getNodeIdStr() != null && !list.get(0).getNodeIdStr().trim().isEmpty()) {
            return list.get(0).getNodeIdStr().trim();
        }
        return "首次连接后生成";
    }

    private void refreshDashboardUi() {
        if (!isAdded() || getView() == null) {
            return;
        }
        Context ctx = requireContext();
        ServiceSnapshot snap = this.currentSnapshot != null ? this.currentSnapshot : ZeroTierOneService.getLatestSnapshot();

        // Planet 模式徽章与摘要
        boolean useCustom = PlanetSyncManager.isUsingCustomPlanet(ctx);
        if (useCustom) {
            PlanetSyncer.PlanetInfo info = PlanetSyncManager.inspectCustomPlanet(ctx);
            this.badgePlanetMode.setText(R.string.planet_mode_custom);
            this.badgePlanetMode.setTextColor(ContextCompat.getColor(ctx, R.color.portal_accent));
            StringBuilder ps = new StringBuilder("自定义 Planet");
            if (info != null) {
                ps.append("（根节点: ").append(info.rootCount)
                        .append(", SHA256: ").append(PlanetSyncManager.shortHash(info.sha256)).append("）");
            }
            this.tvPlanetSummary.setText(ps.toString());
        } else {
            this.badgePlanetMode.setText(R.string.planet_mode_official);
            this.badgePlanetMode.setTextColor(ContextCompat.getColor(ctx, R.color.portal_text_secondary));
            this.tvPlanetSummary.setText("官方默认 Planet");
        }

        // 节点 ID 与版本
        this.nodeIdView.setText(resolveNodeIdDisplay());
        if (snap.nodeOnline) {
            this.nodeStatusView.setText("在线 (ONLINE)");
            this.nodeStatusView.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_ok));
        } else if (snap.serviceState != ZeroTierOneService.STATE_IDLE) {
            this.nodeStatusView.setText("握手中 / 离线");
            this.nodeStatusView.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_warn));
        } else {
            this.nodeStatusView.setText("离线 (未运行)");
            this.nodeStatusView.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_idle));
        }
        this.nodeClientVersionView.setText(snap.coreVersion != null ? ("Core " + snap.coreVersion) : "Core 1.16.2");

        // 当前网络与真实授权/隧道状态（绝不把已添加或未授权误报为已连通）
        if (this.waitingForVpnAuth) {
            this.tvConnectionBadge.setText("等待 VPN 授权");
            this.tvConnectionBadge.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_warn));
            this.tvActiveNetwork.setText(com.zerotier.sdk.util.StringUtils.networkIdToString(this.viewModel.getNetworkId()));
            this.tvAuthTunnelStatus.setText("请在系统弹窗中确认授予 VPN 权限");
            this.tvAssignedIps.setText("--");
        } else if (snap.serviceState == ZeroTierOneService.STATE_IDLE || snap.activeNetworkId == 0L) {
            this.tvConnectionBadge.setText("未连接");
            this.tvConnectionBadge.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_idle));
            this.tvActiveNetwork.setText("--");
            this.tvAuthTunnelStatus.setText("VPN 未运行");
            this.tvAssignedIps.setText("--");
        } else {
            String nwidStr = com.zerotier.sdk.util.StringUtils.networkIdToString(snap.activeNetworkId);
            String nLabel = (snap.networkName != null && !snap.networkName.isEmpty())
                    ? (nwidStr + " (" + snap.networkName + ")") : nwidStr;
            this.tvActiveNetwork.setText(nLabel);

            if (snap.isTrulyConnected()) {
                this.tvConnectionBadge.setText("已连通");
                this.tvConnectionBadge.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_ok));
                this.tvAuthTunnelStatus.setText("已授权 (OK) · TUN 隧道已建立");
            } else {
                String statusDesc = describeNetworkStatus(snap.networkStatus, snap.tunEstablished, snap.nodeOnline);
                boolean isErr = snap.networkStatus == VirtualNetworkStatus.NETWORK_STATUS_ACCESS_DENIED
                        || snap.networkStatus == VirtualNetworkStatus.NETWORK_STATUS_NOT_FOUND
                        || snap.networkStatus == VirtualNetworkStatus.NETWORK_STATUS_PORT_ERROR
                        || snap.networkStatus == VirtualNetworkStatus.NETWORK_STATUS_CLIENT_TOO_OLD;
                this.tvConnectionBadge.setText(isErr ? "未授权 / 异常" : "连接中…");
                this.tvConnectionBadge.setTextColor(ContextCompat.getColor(ctx,
                        isErr ? R.color.portal_status_error : R.color.portal_status_warn));
                this.tvAuthTunnelStatus.setText(statusDesc);
            }

            if (snap.assignedAddresses.isEmpty()) {
                this.tvAssignedIps.setText("尚未分配 IP");
            } else {
                this.tvAssignedIps.setText(String.join("\n", snap.assignedAddresses));
            }
        }

        // 错误信息栏
        String err = this.localUiError != null ? this.localUiError : snap.lastError;
        if (err != null && !err.trim().isEmpty()) {
            this.tvErrorBanner.setText("提示 / 错误：" + err);
            this.tvErrorBanner.setVisibility(View.VISIBLE);
        } else {
            this.tvErrorBanner.setVisibility(View.GONE);
        }
    }

    private String describeNetworkStatus(VirtualNetworkStatus status, boolean tunEstablished, boolean nodeOnline) {
        if (status == null) {
            return nodeOnline ? "节点已在线，正在请求网络配置…" : "正在连接根服务器 (Planet)…";
        }
        switch (status) {
            case NETWORK_STATUS_OK:
                return tunEstablished ? "已授权 (OK) · TUN 隧道已建立" : "已授权 (OK)，等待分配虚拟 IP / 建立 TUN…";
            case NETWORK_STATUS_REQUESTING_CONFIGURATION:
                return "正在请求控制器配置 (REQUESTING_CONFIG)…";
            case NETWORK_STATUS_ACCESS_DENIED:
                return "等待控制器授权 (ACCESS_DENIED)";
            case NETWORK_STATUS_NOT_FOUND:
                return "网络不存在 (NOT_FOUND)";
            case NETWORK_STATUS_PORT_ERROR:
                return "端口错误 (PORT_ERROR)";
            case NETWORK_STATUS_CLIENT_TOO_OLD:
                return "客户端版本过旧 (CLIENT_TOO_OLD)";
            case NETWORK_STATUS_AUTHENTICATION_REQUIRED:
                return "需要认证 (AUTHENTICATION_REQUIRED)";
            default:
                return "未知状态 (" + status + ")";
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onServiceSnapshot(ServiceSnapshot snapshot) {
        this.currentSnapshot = snapshot;
        if (snapshot.serviceState == ZeroTierOneService.STATE_IDLE) {
            this.viewModel.doChangeConnectNetwork(null);
        } else if (snapshot.activeNetworkId != 0L) {
            this.viewModel.doChangeConnectNetwork(snapshot.activeNetworkId);
        }
        refreshDashboardUi();
        updateNetworkListAndNotify();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onIsServiceRunningReply(IsServiceRunningReplyEvent event) {
        if (event.isRunning()) {
            doBindService();
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onNetworkListReply(NetworkListReplyEvent event) {
        var networks = event.getNetworkList();
        if (networks != null) {
            for (var network : networks) {
                this.viewModel.doChangeConnectNetwork(network.getNwid());
            }
        }
        updateNetworkListAndNotify();
        refreshDashboardUi();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onVirtualNetworkConfigChanged(VirtualNetworkConfigChangedEvent event) {
        this.currentSnapshot = ZeroTierOneService.getLatestSnapshot();
        updateNetworkListAndNotify();
        refreshDashboardUi();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onNodeID(NodeIDEvent nodeIDEvent) {
        refreshDashboardUi();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onNodeStatus(NodeStatusEvent event) {
        NodeStatus status = event.getStatus();
        Version version = event.getClientVersion();
        if (status != null && version != null) {
            this.currentSnapshot = ZeroTierOneService.getLatestSnapshot();
        }
        refreshDashboardUi();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onNodeDestroyed(NodeDestroyedEvent event) {
        this.currentSnapshot = ZeroTierOneService.getLatestSnapshot();
        refreshDashboardUi();
        updateNetworkListAndNotify();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onVPNError(VPNErrorEvent event) {
        this.localUiError = event.getMessage();
        Toast.makeText(requireContext(), getString(R.string.toast_vpn_error, event.getMessage()), Toast.LENGTH_LONG).show();
        refreshDashboardUi();
        updateNetworkListAndNotify();
    }

    @Subscribe
    public void onAfterJoinNetworkEvent(AfterJoinNetworkEvent event) {
        if (getActivity() == null) {
            return;
        }
        DaoSession daoSession = ((ZeroTierApplication) requireActivity().getApplication()).getDaoSession();
        List<MoonOrbit> moonOrbits = daoSession.getMoonOrbitDao().loadAll();
        if (moonOrbits != null && !moonOrbits.isEmpty()) {
            this.eventBus.post(new OrbitMoonEvent(moonOrbits));
        }
    }

    public class RecyclerViewAdapter extends RecyclerView.Adapter<RecyclerViewAdapter.ViewHolder> {

        private final List<Network> mValues;

        public RecyclerViewAdapter(List<Network> items) {
            this.mValues = items;
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.list_item_network, parent, false);
            return new ViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull final ViewHolder holder, int position) {
            Network network = mValues.get(position);
            holder.mItem = network;
            holder.mNetworkId.setText(network.getNetworkIdStr());
            String networkName = network.getNetworkName();
            holder.mNetworkName.setText((networkName != null && !networkName.isEmpty())
                    ? networkName : getString(R.string.empty_network_name));

            Context ctx = holder.itemView.getContext();
            ServiceSnapshot snap = NetworkListFragment.this.currentSnapshot;
            boolean isActive = snap != null
                    && snap.serviceState != ZeroTierOneService.STATE_IDLE
                    && snap.activeNetworkId == network.getNetworkId();

            if (isActive) {
                holder.btnToggle.setText(R.string.button_disconnect);
                holder.btnToggle.setBackgroundResource(R.drawable.bg_portal_button_secondary);
                holder.btnToggle.setTextColor(ContextCompat.getColor(ctx, R.color.portal_accent));

                if (snap.isTrulyConnected()) {
                    holder.tvStatusBadge.setText("已连通");
                    holder.tvStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_ok));
                    holder.tvAssignedIp.setText("IP: " + String.join("  ", snap.assignedAddresses));
                    holder.tvAssignedIp.setVisibility(View.VISIBLE);
                } else if (snap.networkStatus == VirtualNetworkStatus.NETWORK_STATUS_ACCESS_DENIED) {
                    holder.tvStatusBadge.setText("等待授权 (ACCESS_DENIED)");
                    holder.tvStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_error));
                    holder.tvAssignedIp.setVisibility(View.GONE);
                } else if (snap.networkStatus == VirtualNetworkStatus.NETWORK_STATUS_NOT_FOUND) {
                    holder.tvStatusBadge.setText("网络不存在");
                    holder.tvStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_error));
                    holder.tvAssignedIp.setVisibility(View.GONE);
                } else {
                    holder.tvStatusBadge.setText("连接中 / 请求配置…");
                    holder.tvStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_warn));
                    holder.tvAssignedIp.setVisibility(View.GONE);
                }
            } else {
                holder.btnToggle.setText(R.string.button_connect);
                holder.btnToggle.setBackgroundResource(R.drawable.bg_portal_button_primary);
                holder.btnToggle.setTextColor(ContextCompat.getColor(ctx, R.color.black));
                holder.tvStatusBadge.setText("未连接");
                holder.tvStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_idle));
                holder.tvAssignedIp.setVisibility(View.GONE);
            }

            holder.btnToggle.setOnClickListener(v -> {
                if (isActive) {
                    disconnectNetwork();
                } else {
                    connectToNetwork(network);
                }
            });
            holder.btnDetail.setOnClickListener(v -> {
                Intent intent = new Intent(requireActivity(), NetworkDetailActivity.class);
                intent.putExtra(NETWORK_ID_MESSAGE, network.getNetworkId());
                startActivity(intent);
            });
            holder.btnDelete.setOnClickListener(v -> showDeleteOverlay(network));
        }

        @Override
        public int getItemCount() {
            return mValues.size();
        }

        public class ViewHolder extends RecyclerView.ViewHolder {
            public final TextView mNetworkId;
            public final TextView mNetworkName;
            public final TextView tvStatusBadge;
            public final TextView tvAssignedIp;
            public final Button btnToggle;
            public final Button btnDetail;
            public final Button btnDelete;
            public Network mItem;

            public ViewHolder(View view) {
                super(view);
                mNetworkId = view.findViewById(R.id.network_list_network_id);
                mNetworkName = view.findViewById(R.id.network_list_network_name);
                tvStatusBadge = view.findViewById(R.id.network_list_status_badge);
                tvAssignedIp = view.findViewById(R.id.network_list_assigned_ip);
                btnToggle = view.findViewById(R.id.btn_network_toggle);
                btnDetail = view.findViewById(R.id.btn_network_detail);
                btnDelete = view.findViewById(R.id.btn_network_delete);
            }
        }
    }
}
