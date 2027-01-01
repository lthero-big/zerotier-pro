package com.vnimy.zerotier.service;

import android.util.Log;

import com.zerotier.sdk.Node;
import com.zerotier.sdk.PacketSender;
import com.zerotier.sdk.ResultCode;

import com.vnimy.zerotier.util.DebugLog;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * UDP 收发线程：支持 Wi-Fi 切换 / 休眠唤醒后平滑更换并重保护底层 DatagramSocket。
 * Modified for PS Portal edition (2027-01-01).
 */
public class UdpCom implements PacketSender, Runnable {
    private static final String TAG = "UdpCom";
    private volatile Node node;
    private volatile DatagramSocket svrSocket;
    private final ZeroTierOneService ztService;
    private final AtomicInteger consecutiveSendErrors = new AtomicInteger(0);

    UdpCom(ZeroTierOneService zeroTierOneService, DatagramSocket datagramSocket) {
        this.svrSocket = datagramSocket;
        this.ztService = zeroTierOneService;
    }

    public void setNode(Node node2) {
        this.node = node2;
    }

    public void updateSocket(DatagramSocket newSocket) {
        this.svrSocket = newSocket;
        this.consecutiveSendErrors.set(0);
    }

    @Override // com.zerotier.sdk.PacketSender
    public int onSendPacketRequested(long j, InetSocketAddress inetSocketAddress, byte[] bArr, int i) {
        DatagramSocket socket = this.svrSocket;
        if (socket == null || socket.isClosed()) {
            return -1;
        }
        try {
            DatagramPacket datagramPacket = new DatagramPacket(bArr, bArr.length, inetSocketAddress);
            DebugLog.d(TAG, "onSendPacketRequested: Sent " + datagramPacket.getLength() + " bytes to " + inetSocketAddress);
            socket.send(datagramPacket);
            this.consecutiveSendErrors.set(0);
            return 0;
        } catch (Exception e) {
            int errors = this.consecutiveSendErrors.incrementAndGet();
            if (errors == 1 || errors % 20 == 0) {
                Log.w(TAG, "UDP send failed (count=" + errors + "): " + e.getMessage());
            }
            if (errors >= 8) {
                this.ztService.requestSocketRecovery("UDP send error: " + e.getMessage());
                this.consecutiveSendErrors.set(0);
            }
            return -1;
        }
    }

    @Override
    public void run() {
        Log.d(TAG, "UDP Listen Thread Started.");
        try {
            long[] jArr = new long[1];
            byte[] bArr = new byte[16384];
            while (!Thread.interrupted()) {
                DatagramSocket socket = this.svrSocket;
                if (socket == null || socket.isClosed()) {
                    try {
                        Thread.sleep(150);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                    continue;
                }
                jArr[0] = 0;
                DatagramPacket datagramPacket = new DatagramPacket(bArr, bArr.length);
                try {
                    socket.receive(datagramPacket);
                    if (datagramPacket.getLength() > 0) {
                        Node currentNode = this.node;
                        if (currentNode == null) {
                            continue;
                        }
                        byte[] bArr2 = new byte[datagramPacket.getLength()];
                        System.arraycopy(datagramPacket.getData(), 0, bArr2, 0, datagramPacket.getLength());
                        DebugLog.d(TAG, "Got " + datagramPacket.getLength() + " Bytes From: "
                                + datagramPacket.getAddress() + ":" + datagramPacket.getPort());
                        ResultCode processWirePacket = currentNode.processWirePacket(
                                System.currentTimeMillis(), -1,
                                new InetSocketAddress(datagramPacket.getAddress(), datagramPacket.getPort()),
                                bArr2, jArr);
                        if (processWirePacket != ResultCode.RESULT_OK) {
                            Log.e(TAG, "processWirePacket returned: " + processWirePacket);
                            this.ztService.shutdown();
                            break;
                        }
                        this.ztService.setNextBackgroundTaskDeadline(jArr[0]);
                    }
                } catch (SocketTimeoutException ignored) {
                } catch (SocketException e) {
                    if (Thread.interrupted()) {
                        break;
                    }
                    // 若是旧 socket 被替换关闭，则继续使用新 socket；否则稍候重试
                    if (this.svrSocket != socket) {
                        Log.d(TAG, "UDP socket rotated, continuing on new socket");
                        continue;
                    }
                    if (socket.isClosed()) {
                        Log.d(TAG, "UDP socket closed, waiting/stopping listen thread");
                        break;
                    }
                    Log.w(TAG, "UDP receive failed, retrying: " + e.getMessage());
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException interrupted) {
                        break;
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "UDP listen thread exited unexpectedly", e);
        }
        Log.d(TAG, "UDP Listen Thread Ended.");
    }
}
