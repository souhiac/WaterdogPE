/*
 * Copyright 2026 WaterdogTEAM
 * Licensed under the GNU General Public License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.gnu.org/licenses/old-licenses/gpl-2.0.html
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.waterdog.waterdogpe.network.connection;

import dev.waterdog.waterdogpe.utils.config.PlayerLanguage;
import dev.waterdog.waterdogpe.network.connection.client.BedrockClientConnection;
import dev.waterdog.waterdogpe.network.connection.client.ClientConnection;
import dev.waterdog.waterdogpe.network.connection.peer.ProxiedBedrockPeer;
import dev.waterdog.waterdogpe.network.protocol.ProtocolVersion;
import dev.waterdog.waterdogpe.network.protocol.user.LoginData;
import dev.waterdog.waterdogpe.network.serverinfo.ServerInfo;
import dev.waterdog.waterdogpe.player.ProxiedPlayer;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.cloudburstmc.netty.channel.nethernet.NetherNetChannel;
import org.cloudburstmc.netty.channel.nethernet.NetherNetChildChannel;
import org.cloudburstmc.netty.channel.nethernet.config.NetherNetAddress;
import org.cloudburstmc.netty.channel.raknet.RakChannel;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.netty.handler.codec.raknet.common.RakSessionCodec;
import org.cloudburstmc.netty.signaling.admission.AdmissionPrincipal;
import org.cloudburstmc.netty.util.nethernet.PlayerInfo;
import org.cloudburstmc.netty.util.nethernet.TransportIdentityBinding;
import org.cloudburstmc.protocol.bedrock.codec.v428.Bedrock_v428;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.BatchCompression;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.encryption.BedrockEncryptionEncoder;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.List;

/**
 * Describes what a player's connection runs over, on both legs of the proxy.
 * <p>
 * Every fact here comes from the live channel rather than the configuration, so the report shows
 * what a session negotiated, not what it was meant to.
 */
public final class ConnectionDiagnostics {

    public static final String UPSTREAM_LEG = "player <-> proxy";
    public static final String DOWNSTREAM_LEG = "proxy <-> server";

    private ConnectionDiagnostics() {
    }

    /**
     * @param note what the value affects, or null when the label says enough
     */
    public record Line(String label, String value, String note) {
        public Line(String label, String value) {
            this(label, value, null);
        }
    }

    /**
     * The client itself and the leg between it and the proxy.
     *
     * @param addresses whether IP addresses and ticket ids may appear
     */
    public static List<Line> upstream(ProxiedPlayer player, boolean addresses) {
        return upstream(player, addresses, PlayerLanguage.ENGLISH);
    }

    public static List<Line> upstream(ProxiedPlayer player, boolean addresses, PlayerLanguage language) {
        List<Line> lines = new ObjectArrayList<>();
        LoginData login = player.getLoginData();
        ProtocolVersion protocol = player.getProtocol();

        lines.add(new Line(language.diagnostic("client"), protocol.getMinecraftVersion() + " (" + language.diagnostic("protocol") + " " + protocol.getProtocol() + ")"));
        String device = player.getDevicePlatform() + (player.getDeviceModel() == null ? "" : " " + player.getDeviceModel());
        lines.add(new Line(language.diagnostic("device"), device));
        lines.add(new Line("Xbox", login.isXboxAuthed() ? language.diagnostic("authenticated") : language.diagnostic("unauthenticated"),
                login.isXboxAuthed() ? null : language.diagnostic("unverified")));
        if (login.getJoinHostname() != null && !login.getJoinHostname().isBlank()) {
            lines.add(new Line(language.diagnostic("joined"), login.getJoinHostname()));
        }

        ProxiedBedrockPeer peer = player.getConnection().getPeer();
        transport(language, lines, peer.getChannel(), player.getConnection().getSocketAddress(), language.diagnostic("upstream"), addresses);
        codecs(language, lines, peer.getChannel(), peer.getTransportProfile(), protocol);
        return lines;
    }

    /**
     * The leg between the proxy and a downstream server.
     */
    public static List<Line> downstream(ClientConnection connection, ProtocolVersion protocol, boolean addresses) {
        return downstream(connection, protocol, addresses, PlayerLanguage.ENGLISH);
    }

    public static List<Line> downstream(ClientConnection connection, ProtocolVersion protocol, boolean addresses, PlayerLanguage language) {
        List<Line> lines = new ObjectArrayList<>();
        ServerInfo server = connection.getServerInfo();
        lines.add(new Line(language.diagnostic("server"), server.getServerName() + " (" + server.getServerType().getIdentifier() + ")"));
        if (addresses) {
            lines.add(new Line("Configured", String.valueOf(server.getAddress())));
        }

        if (connection instanceof BedrockClientConnection bedrock) {
            transport(language, lines, bedrock.getChannel(), connection.getSocketAddress(), language.diagnostic("downstream"), addresses);
            codecs(language, lines, bedrock.getChannel(), profile(bedrock, protocol), protocol);
        } else {
            lines.add(new Line(language.diagnostic("transport"), connection.getClass().getSimpleName()));
            if (addresses) {
                lines.add(new Line("Address", String.valueOf(connection.getSocketAddress())));
            }
            lines.add(new Line(language.diagnostic("ping"), ping(connection.getPing(), language), language.diagnostic("downstream")));
        }
        return lines;
    }

    /**
     * Transports report 0 until their first ping has been answered.
     */
    public static String ping(long millis) {
        return ping(millis, PlayerLanguage.ENGLISH);
    }

    public static String ping(long millis, PlayerLanguage language) {
        return millis <= 0 ? language.diagnostic("waiting") : millis + " ms";
    }

    private static TransportProfile profile(BedrockClientConnection connection, ProtocolVersion protocol) {
        return connection.supportsEncryption() ? TransportProfile.raknet(protocol.getRaknetVersion()) : TransportProfile.NETHERNET;
    }

    private static void transport(PlayerLanguage language, List<Line> lines, Channel channel, SocketAddress address, String leg, boolean addresses) {
        if (channel instanceof RakChannel rak) {
            rakNet(language, lines, rak, address, leg, addresses);
        } else if (channel instanceof NetherNetChannel netherNet) {
            netherNet(language, lines, netherNet, address, leg, addresses);
        } else {
            lines.add(new Line(language.diagnostic("transport"), channel == null ? language.diagnostic("unknown") : channel.getClass().getSimpleName()));
            if (addresses) {
                lines.add(new Line("Address", String.valueOf(address)));
            }
        }
    }

    private static void rakNet(PlayerLanguage language, List<Line> lines, RakChannel channel, SocketAddress address, String leg, boolean addresses) {
        lines.add(new Line(language.diagnostic("transport"), "RakNet", null));
        if (addresses) {
            lines.add(new Line("Address", String.valueOf(address)));
        }
        Integer version = channel.config().getOption(RakChannelOption.RAK_PROTOCOL_VERSION);
        if (version != null) {
            lines.add(new Line(language.diagnostic("raknet"), String.valueOf(version)));
        }
        RakSessionCodec session = channel.rakPipeline().get(RakSessionCodec.class);
        if (session == null) {
            return;
        }
        lines.add(new Line("MTU", language.diagnostic("bytes", String.valueOf(session.getMtu())), null));
        lines.add(new Line(language.diagnostic("ping"), ping(session.getPing(), language), leg));
    }

    private static void netherNet(PlayerLanguage language, List<Line> lines, NetherNetChannel channel, SocketAddress address, String leg, boolean addresses) {
        lines.add(new Line(language.diagnostic("transport"), "NetherNet", language.diagnostic("channels")));

        AdmissionPrincipal admission = channel.attr(AdmissionPrincipal.KEY).get();
        PlayerInfo signaled = channel.attr(NetherNetChildChannel.PLAYER_INFO).get();
        if (admission != null) {
            lines.add(new Line(language.diagnostic("signaling"), language.diagnostic("admission"), addresses ? "ticket " + admission.ticketId() : null));
            lines.add(new Line(language.diagnostic("network"), admission.networkId()));
        } else if (signaled != null) {
            lines.add(new Line(language.diagnostic("signaling"), language.diagnostic("builtin"), language.diagnostic("endpoint")));
            lines.add(new Line(language.diagnostic("network"), signaled.networkId()));
        } else if (channel.remoteAddress() instanceof NetherNetAddress remote) {
            lines.add(new Line(language.diagnostic("signaling"), language.diagnostic("outbound"), language.diagnostic("sent")));
            lines.add(new Line(language.diagnostic("network"), remote.getNetworkId()));
        } else if (channel.parent() != null) {
            lines.add(new Line(language.diagnostic("signaling"), language.diagnostic("external"), language.diagnostic("api")));
        }
        if (addresses && address instanceof InetSocketAddress) {
            // A client channel adopts the selected pair once connected, a child keeps what signaling saw
            lines.add(new Line("Address", String.valueOf(address),
                    channel.parent() == null ? "the media path once connected" : "as seen at signaling"));
        }

        NetherNetChannel.Path path = channel.selectedPath();
        if (path == null) {
            lines.add(new Line(language.diagnostic("path"), language.diagnostic("disconnected"), language.diagnostic("ice")));
        } else {
            lines.add(new Line(language.diagnostic("path"), language.diagnostic("route",
                    candidate(language, path.remote(), path.remoteType(), addresses),
                    candidate(language, path.local(), path.localType(), addresses)), pathNote(language, path)));
            InetAddress signaledIp = signaled == null || signaled.remoteAddress() == null ? null : signaled.remoteAddress().getAddress();
            if (signaledIp != null && path.remote() != null && !signaledIp.equals(path.remote().getAddress())) {
                lines.add(new Line(language.diagnostic("pathAddress"), language.diagnostic("different"),
                        language.diagnostic("media")));
            }
        }

        lines.add(new Line(language.diagnostic("ping"), ping(channel.getPing(), language), language.diagnostic("sctp", leg)));
        int maxMessage = channel.remoteMaxMessageSize();
        if (maxMessage > 0) {
            lines.add(new Line(language.diagnostic("max"), language.diagnostic("bytes", String.valueOf(maxMessage)), null));
        }

        if (channel.parent() != null) {
            lines.add(new Line(language.diagnostic("binding"), binding(language, TransportIdentityBinding.state(channel))));
        }
    }

    private static String candidate(PlayerLanguage language, InetSocketAddress address, String type, boolean addresses) {
        if (!addresses) {
            return type == null ? language.diagnostic("unknown") : type;
        }
        return address + (type == null ? "" : " (" + type + ")");
    }

    /** A peer reflexive candidate is one NAT mapping learned from a check rather than from STUN. */
    private static boolean reflexive(String type) {
        return "srflx".equals(type) || "prflx".equals(type);
    }

    private static String pathNote(PlayerLanguage language, NetherNetChannel.Path path) {
        if ("relay".equals(path.remoteType()) || "relay".equals(path.localType())) {
            return language.diagnostic("turn");
        }
        if (reflexive(path.remoteType()) || reflexive(path.localType())) {
            return language.diagnostic("nat");
        }
        if ("host".equals(path.remoteType()) && "host".equals(path.localType())) {
            return language.diagnostic("local");
        }
        return language.diagnostic("direct");
    }

    private static String binding(PlayerLanguage language, TransportIdentityBinding.State state) {
        return switch (state) {
            case NONE -> language.diagnostic("noIdentity");
            case PENDING -> language.diagnostic("pending");
            case ACCEPTED -> language.diagnostic("accepted");
            case REJECTED -> language.diagnostic("refused");
        };
    }

    private static void codecs(PlayerLanguage language, List<Line> lines, Channel channel, TransportProfile profile, ProtocolVersion protocol) {
        if (channel == null) {
            return;
        }
        if (channel.pipeline().get(BedrockEncryptionEncoder.class) != null) {
            boolean ctr = protocol.getProtocol() >= Bedrock_v428.CODEC.getProtocolVersion();
            lines.add(new Line(language.diagnostic("encryption"), ctr ? "AES-CTR" : "AES-CFB8", language.diagnostic("packets")));
        } else if (!profile.supportsEncryption()) {
            lines.add(new Line(language.diagnostic("encryption"), language.diagnostic("none"), language.diagnostic("dtls")));
        } else {
            lines.add(new Line(language.diagnostic("encryption"), language.diagnostic("none")));
        }

        ChannelHandler handler = channel.pipeline().get(CompressionCodec.NAME);
        if (handler instanceof CompressionCodec codec) {
            BatchCompression compression = codec.getStrategy().getDefaultCompression();
            boolean prefixed = protocol.isAfterOrEqual(ProtocolVersion.MINECRAFT_PE_1_20_60);
            lines.add(new Line(language.diagnostic("compression"), language.diagnostic("level", String.valueOf(compression.getAlgorithm()), String.valueOf(compression.getLevel())),
                    prefixed ? language.diagnostic("algorithm") : language.diagnostic("fixed")));
        } else {
            lines.add(new Line(language.diagnostic("compression"), language.diagnostic("negotiating")));
        }
        lines.add(new Line(language.diagnostic("framing"), language.diagnostic("rules", String.valueOf(profile.codecVersion())),
                null));
    }
}
