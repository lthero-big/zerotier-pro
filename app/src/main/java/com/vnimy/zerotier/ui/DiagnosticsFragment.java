package com.vnimy.zerotier.ui;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;

import com.vnimy.zerotier.BuildConfig;
import com.vnimy.zerotier.R;
import com.vnimy.zerotier.events.PeerInfoReplyEvent;
import com.vnimy.zerotier.events.PeerInfoRequestEvent;
import com.vnimy.zerotier.events.ServiceSnapshot;
import com.vnimy.zerotier.service.DataStore;
import com.vnimy.zerotier.service.PlanetSyncManager;
import com.vnimy.zerotier.service.ZeroTierOneService;
import com.vnimy.zerotier.util.DiagnosticLogger;
import com.vnimy.zerotier.util.NetworkInfoUtils;
import com.vnimy.zerotier.util.PlanetSyncer;
import com.zerotier.sdk.Peer;
import com.zerotier.sdk.PeerPhysicalPath;
import com.zerotier.sdk.util.StringUtils;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.io.File;
import java.util.List;

/**
 * 脱敏诊断与日志导出 Fragment（严禁输出私钥、identity.secret 或访问令牌）。
 * Added for PS Portal edition (2027-01-01).
 */
public class DiagnosticsFragment extends Fragment {

    private TextView tvSummary;
    private TextView tvLogs;
    private TextView tvExportPath;
    private Peer[] latestPeers = null;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_diagnostics, container, false);
        this.tvSummary = view.findViewById(R.id.tv_diag_summary);
        this.tvLogs = view.findViewById(R.id.tv_diag_logs);
        this.tvExportPath = view.findViewById(R.id.tv_diag_export_path);

        view.findViewById(R.id.btn_diag_refresh).setOnClickListener(v -> {
            EventBus.getDefault().post(new PeerInfoRequestEvent());
            renderAll();
        });
        view.findViewById(R.id.btn_diag_export).setOnClickListener(v -> exportLogs());
        view.findViewById(R.id.btn_diag_clear).setOnClickListener(v -> {
            DiagnosticLogger.clear();
            DiagnosticLogger.info("DIAG", "用户已清空运行日志缓存");
            renderAll();
        });

        renderAll();
        return view;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!EventBus.getDefault().isRegistered(this)) {
            EventBus.getDefault().register(this);
        }
        EventBus.getDefault().post(new PeerInfoRequestEvent());
        renderAll();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (EventBus.getDefault().isRegistered(this)) {
            EventBus.getDefault().unregister(this);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onPeerReply(PeerInfoReplyEvent event) {
        this.latestPeers = event.getPeers();
        renderAll();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onSnapshot(ServiceSnapshot snapshot) {
        renderAll();
    }

    private String buildSummaryText() {
        Context ctx = requireContext();
        ServiceSnapshot snap = ZeroTierOneService.getLatestSnapshot();
        StringBuilder sb = new StringBuilder();

        sb.append("[设备与系统环境]\n");
        sb.append("App     : ").append(BuildConfig.APPLICATION_ID).append(" v").append(BuildConfig.VERSION_NAME).append('\n');
        sb.append("Device  : ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (Android ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("ABI     : ").append(String.join(", ", Build.SUPPORTED_ABIS)).append('\n');
        sb.append("/dev/tun: ").append(new File("/dev/tun").exists() ? "存在" : "未找到").append('\n');
        sb.append("VpnDlgs : ").append(isInstalled(ctx, "com.android.vpndialogs") ? "存在" : "缺失").append('\n');
        sb.append("物理网络: ").append(NetworkInfoUtils.getNetworkInfoCurrentConnection(ctx)).append("\n\n");

        sb.append("[Planet 配置]\n");
        boolean useCustom = PlanetSyncManager.isUsingCustomPlanet(ctx);
        sb.append("当前模式: ").append(useCustom ? "自定义 Planet" : "官方默认 Planet").append('\n');
        PlanetSyncer.PlanetInfo pInfo = PlanetSyncManager.inspectCustomPlanet(ctx);
        if (pInfo != null) {
            sb.append("WorldID : ").append(pInfo.worldId).append(" (roots=").append(pInfo.rootCount)
                    .append(", endpoints=").append(pInfo.endpointCount).append(")\n");
            sb.append("SHA-256 : ").append(pInfo.sha256).append('\n');
        }
        String appliedUrl = PlanetSyncManager.appliedUrl(ctx);
        if (appliedUrl != null && !appliedUrl.isEmpty()) {
            sb.append("URL(脱敏): ").append(DiagnosticLogger.sanitizeUrl(appliedUrl)).append('\n');
        }
        sb.append('\n');

        sb.append("[ZeroTier 节点与隧道]\n");
        String nodeId = snap.nodeId != null ? snap.nodeId : DataStore.readPersistedNodeId(ctx);
        sb.append("Node ID : ").append(nodeId != null ? nodeId : "尚未生成").append('\n');
        sb.append("Core Ver: ").append(snap.coreVersion != null ? snap.coreVersion : "1.16.2").append('\n');
        sb.append("在线状态: ").append(snap.nodeOnline ? "ONLINE" : "OFFLINE").append('\n');
        sb.append("活跃网络: ").append(snap.activeNetworkId != 0L ? StringUtils.networkIdToString(snap.activeNetworkId) : "--").append('\n');
        sb.append("网络状态: ").append(snap.networkStatus != null ? snap.networkStatus.toString() : "IDLE").append('\n');
        sb.append("TUN 状态: ").append(snap.tunEstablished ? "已建立" : "未建立").append('\n');
        sb.append("分配 IP : ").append(snap.assignedAddresses.isEmpty() ? "--" : String.join(", ", snap.assignedAddresses)).append('\n');
        sb.append("托管路由: ").append(snap.managedRoutes.isEmpty() ? "--" : String.join("; ", snap.managedRoutes)).append('\n');
        if (snap.lastError != null && !snap.lastError.isEmpty()) {
            sb.append("最近错误: ").append(DiagnosticLogger.sanitize(snap.lastError)).append('\n');
        }

        if (this.latestPeers != null) {
            sb.append("\n[Peers 摘要 (").append(this.latestPeers.length).append(")]\n");
            int limit = Math.min(this.latestPeers.length, 12);
            for (int i = 0; i < limit; i++) {
                Peer p = this.latestPeers[i];
                String pathStr = "RELAY";
                if (p.getPaths() != null) {
                    for (PeerPhysicalPath path : p.getPaths()) {
                        if (path.isPreferred()) {
                            pathStr = com.vnimy.zerotier.util.StringUtils.toString(path.getAddress());
                            break;
                        }
                    }
                }
                sb.append(String.format("%010x", p.getAddress() & 0xffffffffffL))
                        .append(' ').append(p.getRole())
                        .append(" lat=").append(p.getLatency()).append("ms ")
                        .append(pathStr).append('\n');
            }
        }
        return sb.toString();
    }

    private void renderAll() {
        if (!isAdded()) {
            return;
        }
        this.tvSummary.setText(buildSummaryText());
        List<String> entries = DiagnosticLogger.getEntries();
        if (entries.isEmpty()) {
            this.tvLogs.setText("暂无运行时事件日志。发起连接或导入 Planet 后将在此展示脱敏诊断记录。");
        } else {
            StringBuilder sb = new StringBuilder();
            // 最新日志在最上方便于大屏查看
            for (int i = entries.size() - 1; i >= 0; i--) {
                sb.append(entries.get(i)).append('\n');
            }
            this.tvLogs.setText(sb.toString());
        }
    }

    private void exportLogs() {
        try {
            File out = DiagnosticLogger.exportReport(requireContext(), buildSummaryText());
            this.tvExportPath.setText("已导出: " + out.getAbsolutePath());
            Toast.makeText(requireContext(), "已导出脱敏诊断日志:\n" + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
            renderAll();
        } catch (Exception e) {
            Toast.makeText(requireContext(), "导出失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private boolean isInstalled(Context ctx, String pkg) {
        try {
            ctx.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }
}
