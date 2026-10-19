package com.plant.eam.ops.infra;

import com.plant.eam.ops.spi.TimeOffsetMonitoringSource;
import com.plant.eam.ops.spi.TimeOffsetSample;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class InternalNtpTimeOffsetSource implements TimeOffsetMonitoringSource {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_NTP_SERVER_MODE = 4;
    private static final int PROTOCOL_NTP_CURRENT_VERSION = 4;
    private static final int PROTOCOL_NTP_LEGACY_VERSION = 3;
    private static final int PROTOCOL_NTP_STRATUM_MAX = 15;
    private static final int PROTOCOL_PRIVATE_10_PREFIX = 10;
    private static final int PROTOCOL_PRIVATE_172_PREFIX = 172;
    private static final int PROTOCOL_PRIVATE_172_SECOND_MIN = 16;
    private static final int PROTOCOL_PRIVATE_172_SECOND_MAX = 31;

    // hardcode-ok: RFC5905报文/端口/纪元与只读探针资源预算，不是业务告警阈值。
    private static final int PORT = 123;
    private static final int PACKET_BYTES = 48;
    private static final int RECEIVE_MILLIS = 2000;
    private static final long NTP_UNIX_SECONDS = 2208988800L;
    private static final long ERA_SECONDS = 4294967296L;
    private static final double WALL_STABILITY_SECONDS = 0.05;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Clock clock;
    private final String peerAddress;

    public InternalNtpTimeOffsetSource(
            Clock clock, @Value("${eam.deployment.ntp-monitor.peer-address:}") String peerAddress) {
        this.clock = clock;
        this.peerAddress = peerAddress;
    }

    @Override
    public TimeOffsetSample sample() {
        // 规格：08第10节 / Q-330；只读协议观测，不调整本机时钟或业务认证边界。
        try {
            byte[] addressBytes = privateAddress(peerAddress);
            if (addressBytes == null) return unavailable();
            var address = InetAddress.getByAddress(addressBytes); // 不进行DNS解析或服务发现。
            try (var socket = new DatagramSocket()) {
                socket.connect(address, PORT);
                socket.setSoTimeout(RECEIVE_MILLIS);
                int nonce = RANDOM.nextInt(65536);
                long started = System.nanoTime(); // 只计耗时，墙钟时间全部取注入Clock。
                Instant sent = clock.instant();
                byte[] request = new byte[PACKET_BYTES];
                request[0] = 0x23; // hardcode-ok: NTPv4/mode3协议头。
                long seconds = sent.getEpochSecond() + NTP_UNIX_SECONDS;
                long fraction = (long) sent.getNano() * ERA_SECONDS / 1000000000L;
                long origin = ((seconds & 0xffffffffL) << 32) | ((fraction & 0xffff0000L) | nonce);
                if (origin == 0) return unavailable();
                ByteBuffer.wrap(request).putLong(40, origin);
                socket.send(new DatagramPacket(request, request.length));
                var response = new DatagramPacket(new byte[PACKET_BYTES + 1], PACKET_BYTES + 1);
                socket.receive(response);
                Instant received = clock.instant();
                long elapsed = System.nanoTime() - started;
                if (!address.equals(response.getAddress())
                        || response.getPort() != PORT
                        || response.getLength() != PACKET_BYTES) return unavailable();
                return decode(
                        Arrays.copyOf(response.getData(), PACKET_BYTES),
                        origin,
                        sent,
                        received,
                        elapsed);
            }
        } catch (Exception exception) {
            return unavailable(); // 不输出来源、报文或异常；无公网/其他目标重试。
        }
    }

    private TimeOffsetSample decode(
            byte[] response, long origin, Instant sent, Instant received, long elapsedNanos) {
        int header = Byte.toUnsignedInt(response[0]);
        int version = (header >>> 3) & 7;
        int stratum = Byte.toUnsignedInt(response[1]);
        var bytes = ByteBuffer.wrap(response);
        // hardcode-ok: Q-330/Q-416：NTP版本3/4、服务端mode4及LI3拒绝是报文协议。
        if ((header >>> 6) == 3
                || (header & 7) != PROTOCOL_NTP_SERVER_MODE
                || (version != PROTOCOL_NTP_LEGACY_VERSION
                        && version != PROTOCOL_NTP_CURRENT_VERSION)
                // hardcode-ok: Q-330/Q-416：NTP有效stratum1..15及originate偏移24是报文协议。
                || stratum < 1
                || stratum > PROTOCOL_NTP_STRATUM_MAX
                || bytes.getLong(24) != origin
                || bytes.getLong(16) == 0
                || bytes.getLong(32) == 0
                || bytes.getLong(40) == 0
                || elapsedNanos < 0
                || elapsedNanos > RECEIVE_MILLIS * 1000000L) return unavailable();
        double elapsed = elapsedNanos / 1000000000.0;
        double wallElapsed = secondsBetween(sent, received);
        if (wallElapsed < 0 || Math.abs(wallElapsed - elapsed) > WALL_STABILITY_SECONDS)
            return unavailable();
        Instant reference = timestamp(bytes.getLong(16), received);
        Instant serverReceived = timestamp(bytes.getLong(32), received);
        Instant serverSent = timestamp(bytes.getLong(40), received);
        if (reference.isAfter(serverSent) || serverReceived.isAfter(serverSent))
            return unavailable();
        double roundTrip = wallElapsed - secondsBetween(serverReceived, serverSent);
        double offset =
                (secondsBetween(sent, serverReceived) + secondsBetween(received, serverSent)) / 2.0;
        double rootDelay = bytes.getInt(4) / 65536.0;
        double rootDispersion = Integer.toUnsignedLong(bytes.getInt(8)) / 65536.0;
        double precision = Math.scalb(1.0, response[3]);
        double estimate =
                elapsed / 2.0
                        + Math.abs(rootDelay) / 2.0
                        + rootDispersion
                        + precision
                        + WALL_STABILITY_SECONDS;
        if (!Double.isFinite(offset)
                || !Double.isFinite(roundTrip)
                || roundTrip < 0
                || !Double.isFinite(estimate)
                || estimate < 0) return unavailable();
        return new TimeOffsetSample(
                "AVAILABLE",
                offset,
                roundTrip,
                estimate,
                OffsetDateTime.ofInstant(received, ZoneOffset.UTC));
    }

    private Instant timestamp(long wire, Instant anchor) {
        long rawSeconds = wire >>> 32;
        long anchorSeconds = anchor.getEpochSecond() + NTP_UNIX_SECONDS;
        // RFC5905最近时代展开；本机与参考相差小于68年的前提须真实环境核对。
        long era = Math.floorDiv(anchorSeconds - rawSeconds + ERA_SECONDS / 2, ERA_SECONDS);
        long unixSeconds = rawSeconds + era * ERA_SECONDS - NTP_UNIX_SECONDS;
        long nanos = (wire & 0xffffffffL) * 1000000000L / ERA_SECONDS;
        return Instant.ofEpochSecond(unixSeconds, nanos);
    }

    private double secondsBetween(Instant start, Instant end) {
        var difference = Duration.between(start, end);
        return difference.getSeconds() + difference.getNano() / 1000000000.0;
    }

    private byte[] privateAddress(String configured) {
        if (configured == null
                || !configured.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}"))
            return null;
        String[] parts = configured.split("\\.");
        int[] octets = new int[4];
        byte[] result = new byte[4];
        // hardcode-ok: Q-330/Q-416：IPv4地址恰好四个octet。
        for (int index = 0; index < 4; index++) {
            octets[index] = Integer.parseInt(parts[index]);
            // hardcode-ok: Q-330/Q-416：IPv4 octet上界255。
            if (octets[index] > 255) return null;
            result[index] = (byte) octets[index];
        }
        // hardcode-ok: Q-330/Q-416：RFC1918私网10/8、172.16/12，防止厂外访问。
        boolean internal =
                octets[0] == PROTOCOL_PRIVATE_10_PREFIX
                        || (octets[0] == PROTOCOL_PRIVATE_172_PREFIX
                                && octets[1] >= PROTOCOL_PRIVATE_172_SECOND_MIN
                                && octets[1] <= PROTOCOL_PRIVATE_172_SECOND_MAX)
                        // hardcode-ok: Q-330/Q-416：RFC1918私网192.168/16，防止厂外访问。
                        || (octets[0] == 192 && octets[1] == 168);
        // hardcode-ok: Q-330/Q-416：拒绝末octet0/255的既有受信NTP地址合同。
        return internal && octets[3] != 0 && octets[3] != 255 ? result : null;
    }

    private TimeOffsetSample unavailable() {
        return new TimeOffsetSample("UNAVAILABLE", null, null, null, OffsetDateTime.now(clock));
    }
}
