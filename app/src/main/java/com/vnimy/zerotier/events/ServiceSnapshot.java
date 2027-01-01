package com.vnimy.zerotier.events;

import com.zerotier.sdk.VirtualNetworkStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * ZeroTier 服务实时状态快照（确保 UI 展示真实节点/授权/连接/IP/错误状态，不误报已连通）。
 * Added for PS Portal edition (2027-01-01).
 */
public final class ServiceSnapshot {
    public final int serviceState;
    public final long activeNetworkId;
    public final String nodeId;
    public final boolean nodeOnline;
    public final String coreVersion;
    public final VirtualNetworkStatus networkStatus;
    public final String networkName;
    public final boolean tunEstablished;
    public final List<String> assignedAddresses;
    public final List<String> managedRoutes;
    public final String lastError;
    public final long updatedAtMs;

    public ServiceSnapshot(int serviceState,
                           long activeNetworkId,
                           String nodeId,
                           boolean nodeOnline,
                           String coreVersion,
                           VirtualNetworkStatus networkStatus,
                           String networkName,
                           boolean tunEstablished,
                           List<String> assignedAddresses,
                           List<String> managedRoutes,
                           String lastError,
                           long updatedAtMs) {
        this.serviceState = serviceState;
        this.activeNetworkId = activeNetworkId;
        this.nodeId = nodeId;
        this.nodeOnline = nodeOnline;
        this.coreVersion = coreVersion;
        this.networkStatus = networkStatus;
        this.networkName = networkName;
        this.tunEstablished = tunEstablished;
        this.assignedAddresses = assignedAddresses == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(assignedAddresses));
        this.managedRoutes = managedRoutes == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(managedRoutes));
        this.lastError = lastError;
        this.updatedAtMs = updatedAtMs;
    }

    public static ServiceSnapshot idle(String persistedNodeId, String lastError) {
        return new ServiceSnapshot(
                0, 0L, persistedNodeId, false, null,
                null, null, false,
                Collections.emptyList(), Collections.emptyList(),
                lastError, System.currentTimeMillis()
        );
    }

    public boolean isTrulyConnected() {
        return tunEstablished
                && networkStatus == VirtualNetworkStatus.NETWORK_STATUS_OK
                && !assignedAddresses.isEmpty();
    }
}
