package com.vnimy.zerotier.ui.viewmodel;

import android.app.Application;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.vnimy.zerotier.ZeroTierApplication;
import com.vnimy.zerotier.events.NetworkConfigChangedByUserEvent;
import com.vnimy.zerotier.events.VirtualNetworkConfigChangedEvent;
import com.vnimy.zerotier.events.VirtualNetworkConfigReplyEvent;
import com.vnimy.zerotier.events.VirtualNetworkConfigRequestEvent;
import com.vnimy.zerotier.model.Network;
import com.vnimy.zerotier.model.NetworkConfig;
import com.vnimy.zerotier.model.NetworkDao;
import com.zerotier.sdk.VirtualNetworkConfig;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

/**
 * 网络详情的 ViewModel
 * Modified for PS Portal edition (2027-01-01):
 * - 修复全局路由开关变更后未通知 ZeroTierOneService 重新配置 TUN 的问题
 */
public class NetworkDetailModel extends AndroidViewModel {
    private static final String TAG = "NetworkDetailViewModel";
    private final MutableLiveData<Network> network = new MutableLiveData<>();
    private final MutableLiveData<NetworkConfig> networkConfig = new MutableLiveData<>();
    private final MutableLiveData<VirtualNetworkConfig> virtualNetworkConfig = new MutableLiveData<>();
    private final EventBus eventBus = EventBus.getDefault();
    private long networkId = -1;

    public NetworkDetailModel(@NonNull Application application) {
        super(application);
        this.eventBus.register(this);
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        this.eventBus.unregister(this);
    }

    public void doRetrieveDetail(long networkId) {
        this.networkId = networkId;
        doRetrieveNetworkAndConfig();
        doRetrieveVirtualNetworkConfig();
    }

    private void doRetrieveNetworkAndConfig() {
        var networkDao = ((ZeroTierApplication) getApplication())
                .getDaoSession().getNetworkDao();
        var queryResult = networkDao.queryBuilder()
                .where(NetworkDao.Properties.NetworkId.eq(this.networkId))
                .build().forCurrentThread().list();
        if (queryResult.size() != 1) {
            Log.e(TAG, "Network lookup returned " + queryResult.size() + " rows");
            return;
        }
        Network net = queryResult.get(0);
        this.network.setValue(net);
        this.networkConfig.setValue(net.getNetworkConfig());
    }

    private void doRetrieveVirtualNetworkConfig() {
        this.eventBus.post(new VirtualNetworkConfigRequestEvent(this.networkId));
    }

    public void doUpdateRouteViaZeroTier(boolean routeViaZeroTier) {
        var config = this.networkConfig.getValue();
        var net = this.network.getValue();
        if (config == null || net == null) {
            return;
        }
        if (config.getRouteViaZeroTier() == routeViaZeroTier) {
            return;
        }
        config.setRouteViaZeroTier(routeViaZeroTier);
        config.update();
        this.eventBus.post(new NetworkConfigChangedByUserEvent(net));
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onVirtualNetworkConfigReply(VirtualNetworkConfigReplyEvent event) {
        var config = event.getVirtualNetworkConfig();
        if (config == null || config.getNwid() != this.networkId) {
            return;
        }
        this.virtualNetworkConfig.setValue(config);
        var net = this.network.getValue();
        if (net != null) {
            this.network.setValue(net);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onVirtualNetworkConfigChanged(VirtualNetworkConfigChangedEvent event) {
        this.onVirtualNetworkConfigReply(new VirtualNetworkConfigReplyEvent(event.getVirtualNetworkConfig()));
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onNetworkConfigChangedByUser(NetworkConfigChangedByUserEvent event) {
        if (event.getNetwork() != null && event.getNetwork().getNetworkId() == this.networkId) {
            this.networkConfig.setValue(event.getNetwork().getNetworkConfig());
        }
    }

    public LiveData<Network> getNetwork() {
        return network;
    }

    public LiveData<NetworkConfig> getNetworkConfig() {
        return networkConfig;
    }

    public LiveData<VirtualNetworkConfig> getVirtualNetworkConfig() {
        return virtualNetworkConfig;
    }
}
