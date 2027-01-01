package com.vnimy.zerotier.service;

import android.os.ParcelFileDescriptor;
import android.util.Log;

import com.zerotier.sdk.Node;
import com.zerotier.sdk.ResultCode;
import com.zerotier.sdk.VirtualNetworkFrameListener;
import com.zerotier.sdk.util.StringUtils;

import com.vnimy.zerotier.util.DebugLog;
import com.vnimy.zerotier.util.IPPacketUtils;
import com.vnimy.zerotier.util.InetAddressUtils;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Objects;

/**
 * TUN/TAP 适配器：转发 Android TUN 与 ZeroTier 虚拟以太网帧。
 * Modified for PS Portal edition (2027-01-01):
 * - 移除热路径逐包 Log.d，降低串流延迟与 CPU 开销
 * - 修复 TUN 关闭后 IOException 死循环与空指针风险
 */
public class TunTapAdapter implements VirtualNetworkFrameListener {
    public static final String TAG = "TunTapAdapter";
    private static final int ARP_PACKET = 2054;
    private static final int IPV4_PACKET = 2048;
    private static final int IPV6_PACKET = 34525;
    private final HashMap<Route, Long> routeMap = new HashMap<>();
    private final long networkId;
    private final ZeroTierOneService ztService;
    private volatile ARPTable arpTable = new ARPTable();
    private volatile FileInputStream in;
    private volatile NDPTable ndpTable = new NDPTable();
    private volatile Node node;
    private volatile FileOutputStream out;
    private volatile Thread receiveThread;
    private volatile ParcelFileDescriptor vpnSocket;

    public TunTapAdapter(ZeroTierOneService zeroTierOneService, long j) {
        this.ztService = zeroTierOneService;
        this.networkId = j;
    }

    public static long multicastAddressToMAC(InetAddress inetAddress) {
        if (inetAddress instanceof Inet4Address) {
            byte[] address = inetAddress.getAddress();
            return ByteBuffer.wrap(new byte[]{0, 0, 1, 0, 94, (byte) (address[1] & Byte.MAX_VALUE), address[2], address[3]}).getLong();
        } else if (!(inetAddress instanceof Inet6Address)) {
            return 0;
        } else {
            byte[] address2 = inetAddress.getAddress();
            return ByteBuffer.wrap(new byte[]{0, 0, 51, 51, address2[12], address2[13], address2[14], address2[15]}).getLong();
        }
    }

    private void addMulticastRoutes() {
    }

    public void setNode(Node node) {
        this.node = node;
        try {
            var multicastAddress = InetAddress.getByName("224.224.224.224");
            var result = node
                    .multicastSubscribe(this.networkId, multicastAddressToMAC(multicastAddress));
            if (result != ResultCode.RESULT_OK) {
                Log.e(TAG, "Error when calling multicastSubscribe: " + result);
            }
        } catch (UnknownHostException e) {
            Log.e(TAG, e.toString(), e);
        }
    }

    public void setVpnSocket(ParcelFileDescriptor vpnSocket) {
        this.vpnSocket = vpnSocket;
    }

    public void setFileStreams(FileInputStream fileInputStream, FileOutputStream fileOutputStream) {
        this.in = fileInputStream;
        this.out = fileOutputStream;
    }

    public void addRouteAndNetwork(Route route, long networkId) {
        synchronized (this.routeMap) {
            this.routeMap.put(route, networkId);
        }
    }

    public void clearRouteMap() {
        synchronized (this.routeMap) {
            this.routeMap.clear();
            addMulticastRoutes();
        }
    }

    private boolean isIPv4Multicast(InetAddress inetAddress) {
        return (inetAddress.getAddress()[0] & 0xF0) == 224;
    }

    private boolean isIPv6Multicast(InetAddress inetAddress) {
        return (inetAddress.getAddress()[0] & 0xFF) == 0xFF;
    }

    public void startThreads() {
        this.receiveThread = new Thread("Tunnel Receive Thread") {

            @Override
            public void run() {
                if (TunTapAdapter.this.ndpTable == null) {
                    TunTapAdapter.this.ndpTable = new NDPTable();
                }
                if (TunTapAdapter.this.arpTable == null) {
                    TunTapAdapter.this.arpTable = new ARPTable();
                }
                try {
                    Log.d(TunTapAdapter.TAG, "TUN Receive Thread Started");
                    var buffer = ByteBuffer.allocate(32767);
                    buffer.order(ByteOrder.LITTLE_ENDIAN);
                    while (!isInterrupted()) {
                        FileInputStream currentIn = TunTapAdapter.this.in;
                        if (currentIn == null || TunTapAdapter.this.vpnSocket == null) {
                            break;
                        }
                        try {
                            int readCount = currentIn.read(buffer.array());
                            if (readCount > 0) {
                                DebugLog.d(TunTapAdapter.TAG, "Sending packet to ZeroTier. " + readCount + " bytes.");
                                var readData = new byte[readCount];
                                System.arraycopy(buffer.array(), 0, readData, 0, readCount);
                                byte ipVersion = IPPacketUtils.getIPVersion(readData);
                                if (ipVersion == 4) {
                                    TunTapAdapter.this.handleIPv4Packet(readData);
                                } else if (ipVersion == 6) {
                                    TunTapAdapter.this.handleIPv6Packet(readData);
                                }
                                buffer.clear();
                            } else if (readCount < 0) {
                                break;
                            } else {
                                Thread.sleep(10);
                            }
                        } catch (IOException e) {
                            if (isInterrupted() || TunTapAdapter.this.vpnSocket == null) {
                                break;
                            }
                            Log.w(TunTapAdapter.TAG, "Error in TUN Receive: " + e.getMessage());
                            Thread.sleep(100);
                        }
                    }
                } catch (InterruptedException ignored) {
                }
                Log.d(TunTapAdapter.TAG, "TUN Receive Thread ended");
                NDPTable ndp = TunTapAdapter.this.ndpTable;
                if (ndp != null) {
                    ndp.stop();
                    TunTapAdapter.this.ndpTable = null;
                }
                ARPTable arp = TunTapAdapter.this.arpTable;
                if (arp != null) {
                    arp.stop();
                    TunTapAdapter.this.arpTable = null;
                }
            }
        };
        this.receiveThread.start();
    }

    private void handleIPv4Packet(byte[] packetData) {
        Node currentNode = this.node;
        ARPTable arp = this.arpTable;
        if (currentNode == null || arp == null) {
            return;
        }
        boolean isMulticast;
        long destMac;
        var destIP = IPPacketUtils.getDestIP(packetData);
        var sourceIP = IPPacketUtils.getSourceIP(packetData);
        var virtualNetworkConfig = this.ztService.getVirtualNetworkConfig(this.networkId);

        if (virtualNetworkConfig == null || destIP == null || sourceIP == null) {
            return;
        }
        if (isIPv4Multicast(destIP)) {
            var result = currentNode.multicastSubscribe(this.networkId, multicastAddressToMAC(destIP));
            if (result != ResultCode.RESULT_OK) {
                Log.e(TAG, "Error when calling multicastSubscribe: " + result);
            }
            isMulticast = true;
        } else {
            isMulticast = false;
        }
        var route = routeForDestination(destIP);
        var gateway = route != null ? route.getGateway() : null;

        var ztAddresses = virtualNetworkConfig.getAssignedAddresses();
        InetAddress localV4Address = null;
        int cidr = 0;

        for (var address : ztAddresses) {
            if (address.getAddress() instanceof Inet4Address) {
                localV4Address = address.getAddress();
                cidr = address.getPort();
                break;
            }
        }

        var destRoute = InetAddressUtils.addressToRouteNo0Route(destIP, cidr);
        var sourceRoute = InetAddressUtils.addressToRouteNo0Route(sourceIP, cidr);
        if (gateway != null && !Objects.equals(destRoute, sourceRoute)) {
            destIP = gateway;
        }
        if (localV4Address == null) {
            return;
        }

        long localMac = virtualNetworkConfig.getMac();
        long[] nextDeadline = new long[1];
        if (isMulticast || arp.hasMacForAddress(destIP)) {
            if (isIPv4Multicast(destIP)) {
                destMac = multicastAddressToMAC(destIP);
            } else {
                destMac = arp.getMacForAddress(destIP);
            }
            var result = currentNode.processVirtualNetworkFrame(
                    System.currentTimeMillis(), this.networkId, localMac, destMac, IPV4_PACKET, 0, packetData, nextDeadline);
            if (result != ResultCode.RESULT_OK) {
                Log.e(TAG, "Error calling processVirtualNetworkFrame: " + result);
                return;
            }
            DebugLog.d(TAG, "Packet sent to ZT");
            this.ztService.setNextBackgroundTaskDeadline(nextDeadline[0]);
        } else {
            DebugLog.d(TAG, "Unknown dest MAC address, sending ARP for " + destIP);
            destMac = InetAddressUtils.BROADCAST_MAC_ADDRESS;
            packetData = arp.getRequestPacket(localMac, localV4Address, destIP);
            var result = currentNode.processVirtualNetworkFrame(
                    System.currentTimeMillis(), this.networkId, localMac, destMac, ARP_PACKET, 0, packetData, nextDeadline);
            if (result != ResultCode.RESULT_OK) {
                Log.e(TAG, "Error sending ARP packet: " + result);
                return;
            }
            this.ztService.setNextBackgroundTaskDeadline(nextDeadline[0]);
        }
    }

    private void handleIPv6Packet(byte[] packetData) {
        Node currentNode = this.node;
        NDPTable ndp = this.ndpTable;
        if (currentNode == null || ndp == null) {
            return;
        }
        var destIP = IPPacketUtils.getDestIP(packetData);
        var sourceIP = IPPacketUtils.getSourceIP(packetData);
        var virtualNetworkConfig = this.ztService.getVirtualNetworkConfig(this.networkId);

        if (virtualNetworkConfig == null || destIP == null || sourceIP == null) {
            return;
        }
        if (this.isIPv6Multicast(destIP)) {
            var result = currentNode.multicastSubscribe(this.networkId, multicastAddressToMAC(destIP));
            if (result != ResultCode.RESULT_OK) {
                Log.e(TAG, "Error when calling multicastSubscribe: " + result);
            }
        }
        var route = routeForDestination(destIP);
        var gateway = route != null ? route.getGateway() : null;

        var ztAddresses = virtualNetworkConfig.getAssignedAddresses();
        InetAddress localV6Address = null;
        int cidr = 0;

        for (var address : ztAddresses) {
            if (address.getAddress() instanceof Inet6Address) {
                localV6Address = address.getAddress();
                cidr = address.getPort();
                break;
            }
        }

        var destRoute = InetAddressUtils.addressToRouteNo0Route(destIP, cidr);
        var sourceRoute = InetAddressUtils.addressToRouteNo0Route(sourceIP, cidr);
        if (gateway != null && !Objects.equals(destRoute, sourceRoute)) {
            destIP = gateway;
        }
        if (localV6Address == null) {
            return;
        }

        long localMac = virtualNetworkConfig.getMac();
        long[] nextDeadline = new long[1];

        long destMac;
        boolean sendNSPacket = false;
        if (this.isNeighborSolicitation(packetData)) {
            if (ndp.hasMacForAddress(destIP)) {
                destMac = ndp.getMacForAddress(destIP);
            } else {
                destMac = InetAddressUtils.ipv6ToMulticastAddress(destIP);
            }
        } else if (this.isIPv6Multicast(destIP)) {
            destMac = multicastAddressToMAC(destIP);
        } else if (this.isNeighborAdvertisement(packetData)) {
            destMac = ndp.hasMacForAddress(destIP) ? ndp.getMacForAddress(destIP) : 0L;
            sendNSPacket = true;
        } else {
            if (ndp.hasMacForAddress(destIP)) {
                destMac = ndp.getMacForAddress(destIP);
            } else {
                destMac = 0L;
                sendNSPacket = true;
            }
        }

        if (destMac != 0L) {
            var result = currentNode.processVirtualNetworkFrame(
                    System.currentTimeMillis(), this.networkId, localMac, destMac, IPV6_PACKET, 0, packetData, nextDeadline);
            if (result != ResultCode.RESULT_OK) {
                Log.e(TAG, "Error calling processVirtualNetworkFrame: " + result);
            } else {
                DebugLog.d(TAG, "IPv6 Packet sent to ZT");
                this.ztService.setNextBackgroundTaskDeadline(nextDeadline[0]);
            }
        }
        if (sendNSPacket) {
            if (destMac == 0L) {
                destMac = InetAddressUtils.ipv6ToMulticastAddress(destIP);
            }
            packetData = ndp.getNeighborSolicitationPacket(sourceIP, destIP, localMac);
            var result = currentNode.processVirtualNetworkFrame(
                    System.currentTimeMillis(), this.networkId, localMac, destMac, IPV6_PACKET, 0, packetData, nextDeadline);
            if (result != ResultCode.RESULT_OK) {
                Log.e(TAG, "Error calling processVirtualNetworkFrame: " + result);
            } else {
                this.ztService.setNextBackgroundTaskDeadline(nextDeadline[0]);
            }
        }
    }

    public void interrupt() {
        Thread thread = this.receiveThread;
        this.vpnSocket = null;
        FileInputStream currentIn = this.in;
        FileOutputStream currentOut = this.out;
        this.in = null;
        this.out = null;
        if (currentIn != null) {
            try {
                currentIn.close();
            } catch (IOException ignored) {
            }
        }
        if (currentOut != null) {
            try {
                currentOut.close();
            } catch (IOException ignored) {
            }
        }
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(1500);
            } catch (InterruptedException ignored) {
            }
        }
    }

    public void join() throws InterruptedException {
        Thread thread = this.receiveThread;
        if (thread != null) {
            thread.join(1500);
        }
    }

    private boolean isNeighborSolicitation(byte[] packetData) {
        return packetData.length > 40 && packetData[6] == 58 && packetData[40] == -121;
    }

    private boolean isNeighborAdvertisement(byte[] packetData) {
        return packetData.length > 40 && packetData[6] == 58 && packetData[40] == -120;
    }

    public boolean isRunning() {
        var thread = this.receiveThread;
        return thread != null && thread.isAlive();
    }

    @Override
    public void onVirtualNetworkFrame(long networkId, long srcMac, long destMac, long etherType,
                                      long vlanId, byte[] frameData) {
        DebugLog.d(TAG, "Got Virtual Network Frame. " +
                " Network ID: " + StringUtils.networkIdToString(networkId) +
                " Source MAC: " + StringUtils.macAddressToString(srcMac) +
                " Dest MAC: " + StringUtils.macAddressToString(destMac) +
                " Ether type: " + StringUtils.etherTypeToString(etherType) +
                " VLAN ID: " + vlanId + " Frame Length: " + frameData.length);
        FileOutputStream currentOut = this.out;
        Node currentNode = this.node;
        if (this.vpnSocket == null || currentOut == null || currentNode == null) {
            return;
        }
        if (etherType == ARP_PACKET) {
            ARPTable arp = this.arpTable;
            if (arp == null) {
                return;
            }
            var arpReply = arp.processARPPacket(frameData);
            if (arpReply != null && arpReply.getDestMac() != 0 && arpReply.getDestAddress() != null) {
                var networkConfig = currentNode.networkConfig(networkId);
                if (networkConfig == null) {
                    return;
                }
                InetAddress localV4Address = null;
                for (var address : networkConfig.getAssignedAddresses()) {
                    if (address.getAddress() instanceof Inet4Address) {
                        localV4Address = address.getAddress();
                        break;
                    }
                }
                if (localV4Address != null) {
                    var nextDeadline = new long[1];
                    var packetData = arp.getReplyPacket(networkConfig.getMac(),
                            localV4Address, arpReply.getDestMac(), arpReply.getDestAddress());
                    var result = currentNode.processVirtualNetworkFrame(
                            System.currentTimeMillis(), networkId,
                            networkConfig.getMac(), srcMac, ARP_PACKET, 0,
                            packetData, nextDeadline);
                    if (result != ResultCode.RESULT_OK) {
                        Log.e(TAG, "Error sending ARP reply: " + result);
                        return;
                    }
                    this.ztService.setNextBackgroundTaskDeadline(nextDeadline[0]);
                }
            }
        } else if (etherType == IPV4_PACKET) {
            try {
                var sourceIP = IPPacketUtils.getSourceIP(frameData);
                if (sourceIP != null) {
                    if (isIPv4Multicast(sourceIP)) {
                        currentNode.multicastSubscribe(this.networkId, multicastAddressToMAC(sourceIP));
                    } else {
                        ARPTable arp = this.arpTable;
                        if (arp != null) {
                            arp.setAddress(sourceIP, srcMac);
                        }
                    }
                }
                currentOut.write(frameData);
            } catch (Exception e) {
                if (this.vpnSocket != null) {
                    Log.w(TAG, "Error writing IPv4 frame to TUN: " + e.getMessage());
                }
            }
        } else if (etherType == IPV6_PACKET) {
            try {
                var sourceIP = IPPacketUtils.getSourceIP(frameData);
                if (sourceIP != null) {
                    if (isIPv6Multicast(sourceIP)) {
                        currentNode.multicastSubscribe(this.networkId, multicastAddressToMAC(sourceIP));
                    } else {
                        NDPTable ndp = this.ndpTable;
                        if (ndp != null) {
                            ndp.setAddress(sourceIP, srcMac);
                        }
                    }
                }
                currentOut.write(frameData);
            } catch (Exception e) {
                if (this.vpnSocket != null) {
                    Log.w(TAG, "Error writing IPv6 frame to TUN: " + e.getMessage());
                }
            }
        }
    }

    private Route routeForDestination(InetAddress destAddress) {
        synchronized (this.routeMap) {
            for (var route : this.routeMap.keySet()) {
                if (route.belongsToRoute(destAddress)) {
                    return route;
                }
            }
            return null;
        }
    }
}
