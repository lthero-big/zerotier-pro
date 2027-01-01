package com.vnimy.zerotier.ui;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;

import com.vnimy.zerotier.R;
import com.vnimy.zerotier.events.ServiceSnapshot;
import com.vnimy.zerotier.events.StopEvent;
import com.vnimy.zerotier.service.PlanetSyncManager;
import com.vnimy.zerotier.service.ZeroTierOneService;
import com.vnimy.zerotier.util.Constants;
import com.vnimy.zerotier.util.PlanetSyncer;

import org.greenrobot.eventbus.EventBus;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 独立 Planet 设置页面 Fragment：
 * - 手动输入 HTTPS/HTTP Planet URL、下载、严格结构校验、原子应用
 * - 明确展示官方 vs 自定义 Planet、World ID、根节点数、SHA-256 与最近导入结果/失败原因
 * - 下载或校验失败时保留旧配置且不破坏节点身份
 * - 支持一键恢复官方默认配置（无 AlertDialog / PopupWindow / DocumentsUI / 摄像头）
 *
 * Added for PS Portal edition (2027-01-01).
 */
public class PlanetSettingsFragment extends Fragment {

    private TextView tvActiveBadge;
    private TextView tvPlanetDetails;
    private TextView tvResultBox;
    private TextView tvProgress;
    private View boxReconnectHint;
    private EditText etUrl;
    private EditText etToken;
    private EditText etSha256;
    private CheckBox cbAutoUpdate;
    private Button btnDownloadApply;
    private Button btnUseLocal;
    private Button btnResetOfficial;

    private View resetOverlay;
    private Button btnResetCancel;
    private boolean isDownloading = false;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_planet_settings, container, false);

        this.tvActiveBadge = view.findViewById(R.id.tv_planet_active_badge);
        this.tvPlanetDetails = view.findViewById(R.id.tv_planet_details);
        this.tvResultBox = view.findViewById(R.id.tv_planet_result_box);
        this.tvProgress = view.findViewById(R.id.tv_planet_progress);
        this.boxReconnectHint = view.findViewById(R.id.box_reconnect_hint);
        this.etUrl = view.findViewById(R.id.et_planet_url);
        this.etToken = view.findViewById(R.id.et_planet_token);
        this.etSha256 = view.findViewById(R.id.et_planet_sha256);
        this.cbAutoUpdate = view.findViewById(R.id.cb_planet_auto_update);
        this.btnDownloadApply = view.findViewById(R.id.btn_planet_download_apply);
        this.btnUseLocal = view.findViewById(R.id.btn_planet_use_local);
        this.btnResetOfficial = view.findViewById(R.id.btn_planet_reset_official);

        this.resetOverlay = view.findViewById(R.id.planet_reset_overlay);
        this.btnResetCancel = view.findViewById(R.id.btn_reset_cancel);

        loadSavedInputs();

        this.btnDownloadApply.setOnClickListener(v -> startDownloadAndApply());
        this.btnUseLocal.setOnClickListener(v -> {
            if (PlanetSyncManager.switchToExistingCustom(requireContext())) {
                Toast.makeText(requireContext(), "已切换使用本地自定义 Planet", Toast.LENGTH_SHORT).show();
                refreshStatusUi(true);
            } else {
                Toast.makeText(requireContext(), "本地没有有效的自定义 Planet 文件", Toast.LENGTH_SHORT).show();
            }
        });
        this.btnResetOfficial.setOnClickListener(v -> {
            this.resetOverlay.setVisibility(View.VISIBLE);
            this.btnResetCancel.requestFocus();
        });
        this.btnResetCancel.setOnClickListener(v -> this.resetOverlay.setVisibility(View.GONE));
        view.findViewById(R.id.btn_reset_switch_only).setOnClickListener(v -> {
            this.resetOverlay.setVisibility(View.GONE);
            PlanetSyncManager.resetToOfficial(requireContext(), false);
            Toast.makeText(requireContext(), "已切回 ZeroTier 官方默认 Planet", Toast.LENGTH_SHORT).show();
            refreshStatusUi(true);
        });
        view.findViewById(R.id.btn_reset_and_clear).setOnClickListener(v -> {
            this.resetOverlay.setVisibility(View.GONE);
            PlanetSyncManager.resetToOfficial(requireContext(), true);
            loadSavedInputs();
            Toast.makeText(requireContext(), "已恢复官方默认 Planet 并清理自定义配置", Toast.LENGTH_SHORT).show();
            refreshStatusUi(true);
        });
        view.findViewById(R.id.btn_planet_reconnect).setOnClickListener(v -> reconnectActiveNetwork());

        refreshStatusUi(false);
        return view;
    }

    public boolean handleBackPress() {
        if (this.resetOverlay != null && this.resetOverlay.getVisibility() == View.VISIBLE) {
            this.resetOverlay.setVisibility(View.GONE);
            return true;
        }
        return false;
    }

    private void loadSavedInputs() {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        this.etUrl.setText(prefs.getString(Constants.PREF_PLANET_SERVER_URL, ""));
        this.etToken.setText(prefs.getString(Constants.PREF_PLANET_SERVER_TOKEN, ""));
        this.etSha256.setText(prefs.getString(Constants.PREF_PLANET_SERVER_SHA256, ""));
        this.cbAutoUpdate.setChecked(prefs.getBoolean(Constants.PREF_PLANET_SERVER_AUTO_UPDATE, false));
    }

    private void startDownloadAndApply() {
        if (this.isDownloading) {
            return;
        }
        String rawUrl = this.etUrl.getText().toString().trim();
        String urlError = PlanetSyncer.validateUrl(rawUrl);
        if (urlError != null) {
            showResultBanner(false, "URL 校验失败：" + urlError + "（已保留现有配置）");
            return;
        }
        String token = this.etToken.getText().toString().trim();
        String sha256 = this.etSha256.getText().toString().trim();
        if (!sha256.isEmpty()) {
            String cleanSha = sha256.toLowerCase(Locale.US).replace(":", "").replace(" ", "");
            if (!cleanSha.matches("[0-9a-f]{64}")) {
                showResultBanner(false, "SHA-256 格式无效：请输入 64 位十六进制字符或留空");
                return;
            }
        }
        boolean autoUpdate = this.cbAutoUpdate.isChecked();

        this.isDownloading = true;
        setBusyUi(true);
        Context appContext = requireContext().getApplicationContext();

        new Thread(() -> {
            PlanetSyncer.Result result = PlanetSyncManager.downloadAndApply(
                    appContext, rawUrl, token, sha256, autoUpdate);
            if (!isAdded()) {
                return;
            }
            requireActivity().runOnUiThread(() -> {
                if (!isAdded()) {
                    return;
                }
                this.isDownloading = false;
                setBusyUi(false);
                if (result.success) {
                    this.etUrl.setText(PlanetSyncer.normalizeUrl(rawUrl));
                    Toast.makeText(requireContext(), "自定义 Planet 下载校验并应用成功", Toast.LENGTH_SHORT).show();
                    refreshStatusUi(true);
                } else {
                    Toast.makeText(requireContext(), "导入失败：" + result.message, Toast.LENGTH_LONG).show();
                    refreshStatusUi(false);
                }
            });
        }, "PlanetDownload").start();
    }

    private void setBusyUi(boolean busy) {
        this.tvProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
        this.btnDownloadApply.setEnabled(!busy);
        this.btnUseLocal.setEnabled(!busy && PlanetSyncManager.hasValidCustomPlanet(requireContext()));
        this.btnResetOfficial.setEnabled(!busy);
    }

    private void refreshStatusUi(boolean showReconnectIfRunning) {
        Context ctx = requireContext();
        boolean usingCustom = PlanetSyncManager.isUsingCustomPlanet(ctx);
        boolean hasValidLocal = PlanetSyncManager.hasValidCustomPlanet(ctx);
        PlanetSyncer.PlanetInfo info = PlanetSyncManager.inspectCustomPlanet(ctx);

        if (usingCustom) {
            this.tvActiveBadge.setText("自定义 Planet");
            this.tvActiveBadge.setTextColor(ContextCompat.getColor(ctx, R.color.portal_status_ok));
        } else {
            this.tvActiveBadge.setText("官方默认 Planet");
            this.tvActiveBadge.setTextColor(ContextCompat.getColor(ctx, R.color.portal_accent));
        }

        StringBuilder sb = new StringBuilder();
        sb.append("当前模式: ").append(usingCustom ? "自定义私有 Planet" : "ZeroTier 官方默认 Planet").append('\n');
        sb.append("本地文件: ").append(hasValidLocal ? "已保存且通过 World 结构校验" : "未安装自定义文件").append('\n');
        if (info != null) {
            sb.append("World ID: ").append(info.worldId).append(" (0x")
                    .append(Long.toHexString(info.worldId)).append(")\n");
            sb.append("根节点数: ").append(info.rootCount)
                    .append("  ·  端点数: ").append(info.endpointCount).append('\n');
            sb.append("文件大小: ").append(info.fileSize).append(" 字节\n");
            sb.append("SHA-256 : ").append(info.sha256).append('\n');
            if (info.timestamp > 0) {
                String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(new Date(info.timestamp));
                sb.append("签发时间: ").append(ts).append('\n');
            }
        }
        String appliedUrl = PlanetSyncManager.appliedUrl(ctx);
        if (appliedUrl != null && !appliedUrl.isEmpty()) {
            sb.append("来源地址: ").append(appliedUrl).append('\n');
        }
        long lastSync = PlanetSyncManager.lastSyncTimestamp(ctx);
        if (lastSync > 0) {
            String syncStr = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date(lastSync));
            sb.append("上次同步: ").append(syncStr);
        }
        this.tvPlanetDetails.setText(sb.toString().trim());

        String lastMsg = PlanetSyncManager.lastResultMessage(ctx);
        if (lastMsg != null && !lastMsg.isEmpty()) {
            showResultBanner(PlanetSyncManager.lastResultSuccess(ctx), lastMsg);
        } else {
            this.tvResultBox.setVisibility(View.GONE);
        }

        this.btnUseLocal.setEnabled(!this.isDownloading && hasValidLocal && !usingCustom);

        boolean running = ZeroTierOneService.getConnectionState() != ZeroTierOneService.STATE_IDLE;
        this.boxReconnectHint.setVisibility((running && showReconnectIfRunning) ? View.VISIBLE : View.GONE);
    }

    private void showResultBanner(boolean success, String message) {
        Context ctx = requireContext();
        this.tvResultBox.setText((success ? "✓ " : "✗ ") + message);
        this.tvResultBox.setTextColor(ContextCompat.getColor(ctx,
                success ? R.color.portal_status_ok : R.color.portal_status_error));
        this.tvResultBox.setVisibility(View.VISIBLE);
    }

    private void reconnectActiveNetwork() {
        ServiceSnapshot snap = ZeroTierOneService.getLatestSnapshot();
        long activeNwid = snap != null ? snap.activeNetworkId : 0L;
        EventBus.getDefault().post(new StopEvent());
        Intent stopIntent = new Intent(requireActivity(), ZeroTierOneService.class);
        requireActivity().stopService(stopIntent);
        this.boxReconnectHint.setVisibility(View.GONE);
        if (activeNwid != 0L) {
            Intent startIntent = new Intent(requireActivity(), ZeroTierOneService.class);
            startIntent.putExtra(ZeroTierOneService.ZT1_NETWORK_ID, activeNwid);
            requireActivity().startService(startIntent);
            Toast.makeText(requireContext(), "已重新启动 ZeroTier 服务以加载新 Planet", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(requireContext(), "已断开服务，请返回主页面重新连接网络", Toast.LENGTH_SHORT).show();
        }
    }
}
