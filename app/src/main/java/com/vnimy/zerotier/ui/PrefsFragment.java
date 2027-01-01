package com.vnimy.zerotier.ui;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;

import com.vnimy.zerotier.BuildConfig;
import com.vnimy.zerotier.R;
import com.vnimy.zerotier.service.PlanetSyncManager;
import com.vnimy.zerotier.util.Constants;

/**
 * PS Portal 设置页面（普通布局 Fragment，移除 AlertDialog / 文件选择器 / 摄像头 / 外部浏览器依赖）。
 * Modified for PS Portal edition (2027-01-01).
 */
public class PrefsFragment extends Fragment {

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_portal_prefs, container, false);
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());

        CheckBox cbDisableIpv6 = view.findViewById(R.id.cb_pref_disable_ipv6);
        CheckBox cbCellular = view.findViewById(R.id.cb_pref_cellular);

        cbDisableIpv6.setChecked(prefs.getBoolean(Constants.PREF_NETWORK_DISABLE_IPV6, false));
        cbCellular.setChecked(prefs.getBoolean(Constants.PREF_NETWORK_USE_CELLULAR_DATA, false));

        cbDisableIpv6.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.edit().putBoolean(Constants.PREF_NETWORK_DISABLE_IPV6, isChecked).apply();
            Toast.makeText(requireContext(),
                    isChecked ? "已禁用 IPv6（重连后生效）" : "已启用 IPv6（重连后生效）",
                    Toast.LENGTH_SHORT).show();
        });

        cbCellular.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean(Constants.PREF_NETWORK_USE_CELLULAR_DATA, isChecked).apply());

        view.findViewById(R.id.btn_pref_open_planet).setOnClickListener(v ->
                startActivity(new Intent(requireActivity(), PlanetSettingsActivity.class)));
        view.findViewById(R.id.btn_pref_open_diag).setOnClickListener(v ->
                startActivity(new Intent(requireActivity(), DiagnosticsActivity.class)));

        TextView tvAbout = view.findViewById(R.id.tv_pref_about);
        String planetState = PlanetSyncManager.isUsingCustomPlanet(requireContext())
                ? "自定义 Planet" : "官方默认 Planet";
        tvAbout.setText(
                "应用版本：ZeroTier Portal v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.APPLICATION_ID + ")\n"
                        + "ZeroTier 核心：ZeroTierOne 1.16.2 (arm64-v8a)\n"
                        + "当前 Planet：" + planetState + "\n\n"
                        + "开源协议与上游署名：\n"
                        + "• 应用层基于 vnimy/ZeroTier-Android 与 kaaass/ZerotierFix（GNU GPL v2.0）修改适配 PlayStation Portal。\n"
                        + "• 网络协议核心使用 zerotier/ZeroTierOne（MPL-2.0）。\n"
                        + "• 本客户端为非官方开源适配版，与 ZeroTier, Inc. 及 Sony Interactive Entertainment 无隶属关系。\n\n"
                        + "PS Portal 兼容说明：\n"
                        + "• 全部操作均在独立普通页面完成，不使用 PopupWindow、OverflowMenu、AlertDialog、系统文件选择器或摄像头。\n"
                        + "• 保持普通 APK 可安装与卸载，不修改系统分区，不绕过 Android VpnService 授权机制。"
        );

        return view;
    }
}
