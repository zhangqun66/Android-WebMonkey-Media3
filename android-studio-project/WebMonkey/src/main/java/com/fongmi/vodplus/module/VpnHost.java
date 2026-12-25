/* VPN 会话可用的系统能力，TUN 描述符由宿主统一兜底释放。 */
package com.fongmi.vodplus.module;

import android.net.Network;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import java.net.DatagramSocket;
import java.net.Socket;

public interface VpnHost {
    VpnService.Builder builder();

    ParcelFileDescriptor establish(VpnService.Builder builder) throws Exception;

    boolean protect(int socket);

    boolean protect(Socket socket);

    boolean protect(DatagramSocket socket);

    boolean setUnderlyingNetworks(Network[] networks);

    void status(String text);

    void stop();
}
