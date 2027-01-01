package com.vnimy.zerotier.ui;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;

import com.vnimy.zerotier.R;
import com.vnimy.zerotier.ZeroTierApplication;
import com.vnimy.zerotier.model.DaoSession;
import com.vnimy.zerotier.model.DnsServer;
import com.vnimy.zerotier.model.DnsServerDao;
import com.vnimy.zerotier.model.Network;
import com.vnimy.zerotier.model.NetworkConfig;
import com.vnimy.zerotier.model.NetworkDao;
import com.vnimy.zerotier.util.DatabaseUtils;
import com.vnimy.zerotier.util.NetworkIdUtils;

import org.apache.commons.validator.routines.InetAddressValidator;

import java.util.Locale;

/**
 * 高级添加网络页面（移除摄像头/扫码依赖，默认仅虚拟网段路由、无 DNS 接管）。
 * Modified for PS Portal edition (2027-01-01).
 */
public class JoinNetworkFragment extends Fragment {
    public static final String TAG = "JoinNetwork";

    private int mDNSMode = 0;
    private CheckBox mDefaultRouteCheckBox;
    private Button mJoinButton;
    private EditText mNetworkIdTextView;
    private EditText etDnsV4_1;
    private EditText etDnsV4_2;
    private View customDnsBox;

    @Override
    public View onCreateView(@NonNull LayoutInflater layoutInflater, ViewGroup viewGroup, Bundle bundle) {
        View view = layoutInflater.inflate(R.layout.fragment_join_network, viewGroup, false);

        this.mNetworkIdTextView = view.findViewById(R.id.join_network_edit_text);
        this.mDefaultRouteCheckBox = view.findViewById(R.id.join_network_default_route);
        this.mJoinButton = view.findViewById(R.id.button_join_network);
        this.etDnsV4_1 = view.findViewById(R.id.et_dns_v4_1);
        this.etDnsV4_2 = view.findViewById(R.id.et_dns_v4_2);
        this.customDnsBox = view.findViewById(R.id.box_custom_dns_inputs);

        this.mDefaultRouteCheckBox.setChecked(false);
        this.mJoinButton.setEnabled(false);

        RadioGroup rgDns = view.findViewById(R.id.rg_dns_mode);
        rgDns.setOnCheckedChangeListener((group, checkedId) -> {
            if (checkedId == R.id.rb_dns_network) {
                this.mDNSMode = 1;
                this.customDnsBox.setVisibility(View.GONE);
            } else if (checkedId == R.id.rb_dns_custom) {
                this.mDNSMode = 2;
                this.customDnsBox.setVisibility(View.VISIBLE);
            } else {
                this.mDNSMode = 0;
                this.customDnsBox.setVisibility(View.GONE);
            }
        });

        this.mNetworkIdTextView.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String text = s.toString().trim();
                boolean valid = text.matches("[0-9a-fA-F]{16}");
                mJoinButton.setEnabled(valid);
            }
        });

        this.mJoinButton.setOnClickListener(v -> saveNetwork());
        return view;
    }

    private void saveNetwork() {
        String idStr = this.mNetworkIdTextView.getText().toString().trim().toLowerCase(Locale.US);
        if (!idStr.matches("[0-9a-f]{16}")) {
            Toast.makeText(requireContext(), "请输入 16 位十六进制 Network ID", Toast.LENGTH_SHORT).show();
            return;
        }
        long nwid = NetworkIdUtils.hexStringToLong(idStr);
        boolean routeViaZt = this.mDefaultRouteCheckBox.isChecked();

        DatabaseUtils.writeLock.lock();
        try {
            DaoSession daoSession = ((ZeroTierApplication) requireActivity().getApplication()).getDaoSession();
            NetworkDao networkDao = daoSession.getNetworkDao();
            if (!networkDao.queryBuilder().where(NetworkDao.Properties.NetworkId.eq(nwid)).build().forCurrentThread().list().isEmpty()) {
                Toast.makeText(requireContext(), "该网络已存在", Toast.LENGTH_SHORT).show();
                requireActivity().finish();
                return;
            }
            NetworkConfig networkConfig = new NetworkConfig();
            networkConfig.setId(nwid);
            networkConfig.setRouteViaZeroTier(routeViaZt);
            networkConfig.setDnsMode(this.mDNSMode);
            if (this.mDNSMode == 2) {
                DnsServerDao dnsServerDao = daoSession.getDnsServerDao();
                daoSession.queryBuilder(DnsServer.class)
                        .where(DnsServerDao.Properties.NetworkId.eq(nwid))
                        .buildDelete().forCurrentThread().executeDeleteWithoutDetachingEntities();
                daoSession.clear();
                insertDnsIfValid(dnsServerDao, nwid, this.etDnsV4_1.getText().toString().trim());
                insertDnsIfValid(dnsServerDao, nwid, this.etDnsV4_2.getText().toString().trim());
                networkConfig.setUseCustomDNS(true);
            } else {
                networkConfig.setUseCustomDNS(false);
            }
            daoSession.getNetworkConfigDao().insertOrReplace(networkConfig);

            Network network = new Network();
            network.setNetworkId(nwid);
            network.setNetworkIdStr(idStr);
            network.setNetworkConfigId(nwid);
            networkDao.insert(network);
            Log.i(TAG, "Saved network " + idStr + ", routeViaZt=" + routeViaZt + ", dnsMode=" + this.mDNSMode);
            Toast.makeText(requireContext(), "已保存网络 " + idStr, Toast.LENGTH_SHORT).show();
        } finally {
            DatabaseUtils.writeLock.unlock();
        }
        requireActivity().finish();
    }

    private void insertDnsIfValid(DnsServerDao dao, long nwid, String ip) {
        if (!ip.isEmpty() && InetAddressValidator.getInstance().isValid(ip)) {
            DnsServer server = new DnsServer();
            server.setNameserver(ip);
            server.setNetworkId(nwid);
            dao.insert(server);
        }
    }
}
