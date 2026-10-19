package com.plant.eam.ops.infra;

import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;

/** Q-379：只核部署绑定形状；只有后续实际mTLS核验才能产生可信远程样本。 */
record RemoteHostMonitorEndpoint(
        Role role, URI uri, String sslBundle, String peerCertificateSha256) {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_TCP_PORT_MAX = 65535;

    private static final String STATUS_PATH = "/_eam/host-monitor/current.json";

    enum Role {
        BACKUP,
        DMZ
    }

    RemoteHostMonitorEndpoint {
        if (role == null
                || uri == null
                || sslBundle == null
                || peerCertificateSha256 == null
                || !sslBundle.matches("[A-Za-z][A-Za-z0-9._-]{0,127}")
                || !peerCertificateSha256.matches("[A-Fa-f0-9]{64}")) {
            throw invalid();
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())
                || uri.isOpaque()
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || !STATUS_PATH.equals(uri.getRawPath())
                || uri.getHost() == null
                || uri.getPort() == 0
                // hardcode-ok: Q-379/Q-416：TCP端口范围及URI默认端口-1是协议形状。
                || uri.getPort() < -1
                || uri.getPort() > PROTOCOL_TCP_PORT_MAX
                // hardcode-ok: Q-379/Q-416：512字符为受信端点URI资源预算。
                || uri.toString().length() > 512) {
            throw invalid();
        }
        if (!privateLiteral(uri.getHost())) throw invalid();
        peerCertificateSha256 = peerCertificateSha256.toLowerCase(Locale.ROOT);
    }

    private static boolean privateLiteral(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        try {
            if (host.indexOf(':') >= 0) {
                if (!host.matches("[A-Fa-f0-9:]{2,45}")) return false;
                // JDK25字面量API，不调用getByName/DNS或服务发现。
                byte[] bytes = InetAddress.ofLiteral(host).getAddress();
                // hardcode-ok: Q-379/Q-416：IPv6十六字节和fc00::/7掩码为私网协议。
                return bytes.length == 16 && (Byte.toUnsignedInt(bytes[0]) & 0xfe) == 0xfc;
            }
            String[] parts = host.split("\\.", -1);
            // hardcode-ok: Q-379/Q-416：IPv4地址恰好四个octet。
            if (parts.length != 4) return false;
            int[] values = new int[4];
            for (int index = 0; index < parts.length; index++) {
                if (!parts[index].matches("0|[1-9][0-9]{0,2}")) return false;
                values[index] = Integer.parseInt(parts[index]);
                // hardcode-ok: Q-379/Q-416：IPv4 octet上界255。
                if (values[index] > 255) return false;
            }
            // hardcode-ok: Q-379/Q-416：RFC1918私网10/8，非企业组织或策略编号。
            return values[0] == 10
                    // hardcode-ok: Q-379/Q-416：RFC1918私网172.16/12，防止厂外访问。
                    || values[0] == 172 && values[1] >= 16 && values[1] <= 31
                    // hardcode-ok: Q-379/Q-416：RFC1918私网192.168/16，防止厂外访问。
                    || values[0] == 192 && values[1] == 168;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static IllegalArgumentException invalid() {
        // 不回显端点、TLS材料引用或原异常。
        return new IllegalArgumentException("远程主机监测受信端点配置无效");
    }
}
