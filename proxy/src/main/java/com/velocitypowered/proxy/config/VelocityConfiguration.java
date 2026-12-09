/*
 * Copyright (C) 2018-2026 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.velocitypowered.proxy.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.google.common.base.MoreObjects;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.gson.annotations.Expose;
import com.btcvelocity.proxy.bridge.BackendCircuitBreaker;
import com.btcvelocity.proxy.config.migration.BtcConfigMigrations;
import com.btcvelocity.proxy.observability.MetricsEndpoint;
import com.btcvelocity.proxy.security.GeyserListenerAddress;
import com.btcvelocity.proxy.security.AdmissionStats;
import com.btcvelocity.proxy.security.AttackMode;
import com.btcvelocity.proxy.security.AttackModeSettings;
import com.btcvelocity.proxy.security.BackendAddresses;
import com.btcvelocity.proxy.security.ConnectionAdmission;
import com.btcvelocity.proxy.security.HandshakeHosts;
import com.btcvelocity.proxy.security.PluginChannels;
import com.btcvelocity.proxy.security.TrustedProxies;
import com.velocitypowered.api.proxy.config.BackendServerConfig;
import com.velocitypowered.api.proxy.config.ProxyConfig;
import com.velocitypowered.api.proxy.server.PlayerInfoForwarding;
import com.velocitypowered.api.util.Favicon;
import com.velocitypowered.api.util.ServerLink;
import com.velocitypowered.proxy.config.migration.ConfigurationMigration;
import com.velocitypowered.proxy.config.migration.ForwardingMigration;
import com.velocitypowered.proxy.config.migration.KeyAuthenticationMigration;
import com.velocitypowered.proxy.config.migration.MiniMessageTranslationsMigration;
import com.velocitypowered.proxy.config.migration.MotdAlignmentMigration;
import com.velocitypowered.proxy.config.migration.MotdMigration;
import com.velocitypowered.proxy.config.migration.PacketLimiterMigration;
import com.velocitypowered.proxy.config.migration.PingPassthroughMigration;
import com.velocitypowered.proxy.config.migration.TransferIntegrationMigration;
import com.velocitypowered.proxy.util.AddressUtil;
import com.velocitypowered.proxy.util.MotdRenderer;
import com.velocitypowered.proxy.util.ratelimit.Ratelimiter;
import com.velocitypowered.proxy.util.ratelimit.Ratelimiters;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.jetbrains.annotations.NotNull;

/**
 * Velocity's configuration.
 */
@SuppressWarnings("unchecked")
public final class VelocityConfiguration implements ProxyConfig {

  private static final Logger LOGGER = LogManager.getLogger(VelocityConfiguration.class);

  private static final String UNBOUNDED = "UNBOUNDED";

  // advanced.status-cache-ttl: the only negative value accepted, same meaning as 0 (cache off).
  private static final double STATUS_CACHE_OFF = -1;

  // Sources the connection limiter follows at once (a few MB); beyond it the oldest are forgotten,
  // which can only let connections through.
  private static final long MAX_RATE_LIMITED_SOURCES = 100_000;

  @Expose
  private String bind = "0.0.0.0:25565";

  @Expose
  private String motdLine1 = "<aqua>BTC Proxy Core";

  @Expose
  private String motdLine2 = "<yellow>Modern Minecraft 26.3 Only";

  @Expose
  private int motdWidth = MotdRenderer.DEFAULT_MOTD_WIDTH;

  private @MonotonicNonNull Component motdAsComponent;

  @Expose
  private List<String> motdHover = List.of("");

  private List<@MonotonicNonNull Component> motdHoverComponents;

  @Expose
  private int showMaxPlayers = 500;

  @Expose
  private boolean onlineMode = true;

  @Expose
  private boolean preventClientProxyConnections = false;

  @Expose
  private PlayerInfoForwarding playerInfoForwardingMode = PlayerInfoForwarding.NONE;

  private byte[] forwardingSecret = generateRandomString(12).getBytes(StandardCharsets.UTF_8);

  @Expose
  private boolean announceForge = false;

  @Expose
  private boolean kickExistingPlayers = false;

  @Expose
  private boolean kickExistingPlayersCheckIp = false;

  @Expose
  private PingPassthroughMode pingPassthrough = PingPassthroughMode.DEFAULT;
  @Expose
  private boolean samplePlayersInPing = false;

  private final Servers servers;

  private final ForcedHosts forcedHosts;

  /**
   * Controls which built-in proxy commands are enabled.
   */
  @Expose
  private final Commands commands;

  /**
   * Maps command aliases to their underlying command paths.
   */
  @Expose
  private final CommandAliases commandAliases;

  /**
   * Maps proxy command aliases to their underlying command executions.
   * These are new commands that execute other commands when invoked.
   */
  @Expose
  private final ProxyCommandAliases proxyCommandAliases;

  @Expose
  private final Advanced advanced;

  @Expose
  private final Query query;

  private final Metrics metrics;

  private final Observability observability;

  /**
   * Redis configuration used for multi-proxy functionality.
   */
  @Expose
  private final Redis redis;

  private final @Nullable Postgres postgres;

  /**
   * Queue configuration used for handling players attempting to connect to servers.
   */
  @Expose
  private final Queue queue;

  /**
   * Security configuration for anti-decompression-bomb protection and other network-layer
   * safeguards.
   */
  @Expose
  private final Security security;

  @Expose
  private boolean enablePlayerAddressLogging = true;

  private @Nullable Favicon favicon;

  @Expose
  private boolean forceKeyAuthentication = true;

  @Expose
  private PacketLimiterConfig packetLimiterConfig = PacketLimiterConfig.DEFAULT;

  @Expose
  private boolean logPlayerConnections = true;

  /**
   * Whether to log all player disconnections.
   */
  @Expose
  private boolean logPlayerDisconnections = true;

  /**
   * Whether to log connections that fail authentication or timeout.
   */
  @Expose
  private boolean logOfflineConnections = true;

  /**
   * Whether to disable Forge negotiation and related plugin messages.
   */
  @Expose
  private boolean disableForge = false;

  /**
   * Whether to enforce that clients use Mojang's chat signing mechanism.
   */
  @Expose
  private boolean enforceChatSigning = true;

  /**
   * Whether the proxy should tell client that proxy prevents chat reports, useful in NoChatReports mod. (1.19+).
   */
  @Expose
  private boolean preventsChatReports = false;

  /**
   * Whether to translate MiniMessage headers and footers into legacy color codes.
   */
  @Expose
  private boolean translateHeaderFooter = true;

  /**
   * Whether to log minimum supported client version in console.
   */
  @Expose
  private boolean logMinimumVersion = false;

  /**
   * The lowest allowed Minecraft client version that can connect to the proxy.
   */
  @Expose
  private String minimumVersion = "26.3";

  /**
   * The highest allowed Minecraft client version that can connect to the proxy.
   * Set to "UNBOUNDED" to allow any version up to the protocol maximum.
   */
  @Expose
  private String maximumVersion = UNBOUNDED;

  @Expose
  private Map<String, List<String>> slashServers = new HashMap<>();

  @Expose
  private Map<String, List<ServerLink>> serverLinks = new HashMap<>();

  /**
   * A list of configured proxy instances, used in multi-proxy setups.
   */
  @Expose
  private List<ProxyAddress> proxyAddresses = new ArrayList<>();

  /**
   * Filter strategy used to select the best proxy from {@link #proxyAddresses}.
   */
  @Expose
  private DynamicProxyFilterMode dynamicProxyFilter;

  private VelocityConfiguration(final String bind, final String motdLine1, final String motdLine2,
                                final int motdWidth, final List<String> motdHover,
                                final int showMaxPlayers, final boolean onlineMode,
                                final boolean preventClientProxyConnections, final boolean announceForge,
                                final PlayerInfoForwarding playerInfoForwardingMode, final byte[] forwardingSecret,
                                final boolean kickExistingPlayers, final boolean kickExistingPlayersCheckIp,
                                final PingPassthroughMode pingPassthrough,
                                final boolean samplePlayersInPing, final boolean enablePlayerAddressLogging,
                                final Servers servers, final ForcedHosts forcedHosts, final CommandAliases commandAliases,
                                final ProxyCommandAliases proxyCommandAliases, final Commands commands, final Advanced advanced,
                                final Query query, final Metrics metrics,
                                final Observability observability, final boolean forceKeyAuthentication,
                                final PacketLimiterConfig packetLimiterConfig,
                                final boolean logPlayerConnections, final boolean logPlayerDisconnections,
                                final boolean logOfflineConnections, final boolean disableForge,
                                final boolean enforceChatSigning, final boolean preventsChatReports, final boolean translateHeaderFooter,
                                final boolean logMinimumVersion, final String minimumVersion,
                                final String maximumVersion,
                                final Redis redis, final @Nullable Postgres postgres,
                                final Queue queue, final Security security,
                                final Map<String, List<String>> slashServers,
                                final Map<String, List<ServerLink>> serverLinks, final List<ProxyAddress> proxyAddresses,
                                final DynamicProxyFilterMode dynamicProxyFilter) {
    this.bind = bind;
    this.motdLine1 = motdLine1;
    this.motdLine2 = motdLine2;
    this.motdWidth = motdWidth;
    this.motdHover = motdHover;
    this.showMaxPlayers = showMaxPlayers;
    this.onlineMode = onlineMode;
    this.preventClientProxyConnections = preventClientProxyConnections;
    this.announceForge = announceForge;
    this.playerInfoForwardingMode = playerInfoForwardingMode;
    this.forwardingSecret = forwardingSecret;
    this.kickExistingPlayers = kickExistingPlayers;
    this.kickExistingPlayersCheckIp = kickExistingPlayersCheckIp;
    this.pingPassthrough = pingPassthrough;
    this.samplePlayersInPing = samplePlayersInPing;
    this.enablePlayerAddressLogging = enablePlayerAddressLogging;
    this.servers = servers;
    this.forcedHosts = forcedHosts;
    this.commandAliases = commandAliases;
    this.proxyCommandAliases = proxyCommandAliases;
    this.commands = commands;
    this.advanced = advanced;
    this.query = query;
    this.metrics = metrics;
    this.observability = observability;
    this.forceKeyAuthentication = forceKeyAuthentication;
    this.packetLimiterConfig = packetLimiterConfig;
    this.logPlayerConnections = logPlayerConnections;
    this.logPlayerDisconnections = logPlayerDisconnections;
    this.logOfflineConnections = logOfflineConnections;
    this.disableForge = disableForge;
    this.enforceChatSigning = enforceChatSigning;
    this.preventsChatReports = preventsChatReports;
    this.translateHeaderFooter = translateHeaderFooter;
    this.logMinimumVersion = logMinimumVersion;
    this.minimumVersion = minimumVersion;
    this.maximumVersion = maximumVersion;
    this.redis = redis;
    this.postgres = postgres;
    this.queue = queue;
    this.security = security;
    this.slashServers = slashServers;
    this.serverLinks = serverLinks;
    this.proxyAddresses = proxyAddresses;
    this.dynamicProxyFilter = dynamicProxyFilter;
  }

  /**
   * Attempts to validate the configuration.
   *
   * @return {@code true} if the configuration is sound, {@code false} if not
   */
  @SuppressWarnings("BooleanMethodIsAlwaysInverted")
  public boolean validate() {
    boolean valid = true;

    if (bind.isEmpty()) {
      LOGGER.error("'bind' option is empty.");
      valid = false;
    } else {
      try {
        AddressUtil.parseAddress(bind);
      } catch (IllegalArgumentException e) {
        LOGGER.error("'bind' option does not specify a valid IP address.", e);
        valid = false;
      }
    }

    if (!onlineMode) {
      LOGGER.warn("The proxy is running in offline mode! This is a security risk and you will NOT "
          + "receive any support!");
    }

    switch (playerInfoForwardingMode) {
      case NONE -> LOGGER.warn("Player info forwarding is disabled! All players will appear to be connecting "
              + "from the proxy and will have offline-mode UUIDs.");
      case MODERN, BUNGEEGUARD -> {
        if (forwardingSecret == null || forwardingSecret.length == 0) {
          LOGGER.error("You don't have a forwarding secret set. This is required for security.");
          valid = false;
        }
      }
      default -> {
      }
    }

    if (servers.getBackendServers().isEmpty()) {
      LOGGER.warn("You don't have any servers configured.");
    }

    for (Map.Entry<String, BackendServerConfig> entry : servers.getBackendServers().entrySet()) {
      try {
        AddressUtil.parseAddress(entry.getValue().address());
      } catch (IllegalArgumentException e) {
        LOGGER.error("Server {} does not have a valid IP address.", entry.getKey(), e);
        valid = false;
      }

      PlayerInfoForwarding mode = entry.getValue().forwardingMode();
      if (mode == PlayerInfoForwarding.MODERN || mode == PlayerInfoForwarding.BUNGEEGUARD) {
        if (forwardingSecret == null || forwardingSecret.length == 0) {
          LOGGER.error("You don't have a forwarding secret set. This is required if "
                  + "you are using MODERN or BUNGEEGUARD forwarding modes.");
          valid = false;
        }
      }
    }

    for (String s : servers.getAttemptConnectionOrder()) {
      if (!servers.getBackendServers().containsKey(s)) {
        LOGGER.error("Fallback server {} is not registered in your configuration!", s);
        valid = false;
      }
    }

    final Map<String, List<String>> configuredForcedHosts = forcedHosts.getForcedHosts();
    if (!configuredForcedHosts.isEmpty()) {
      for (Map.Entry<String, List<String>> entry : configuredForcedHosts.entrySet()) {
        if (entry.getValue().isEmpty()) {
          LOGGER.error("Forced host '{}' does not contain any servers", entry.getKey());
          valid = false;
          continue;
        }

        for (String server : entry.getValue()) {
          if (!servers.getBackendServers().containsKey(server)) {
            LOGGER.error("Server '{}' for forced host '{}' does not exist", server, entry.getKey());
            valid = false;
          }
        }
      }
    }

    for (Map.Entry<String, List<String>> entry : slashServers.entrySet()) {
      if (entry.getValue().isEmpty()) {
        LOGGER.error("Slash server alias '{}' does not contain any servers", entry.getKey());
        valid = false;
        continue;
      }

      if (!servers.getBackendServers().containsKey(entry.getKey())) {
        LOGGER.error("Server '{}' does not exist in slash server aliases", entry.getKey());
        valid = false;
      }
    }

    try {
      getMotd();
    } catch (Exception e) {
      LOGGER.error("Can't parse your MOTD", e);
      valid = false;
    }

    try {
      getMotdHover();
    } catch (Exception e) {
      LOGGER.error("Can't parse your MOTD hover", e);
      valid = false;
    }

    if (advanced.compressionLevel < -1 || advanced.compressionLevel > 9) {
      LOGGER.error("Invalid compression level {}", advanced.compressionLevel);
      valid = false;
    } else if (advanced.compressionLevel == 0) {
      LOGGER.warn("ALL packets going through the proxy will be uncompressed. This will increase "
          + "bandwidth usage.");
    }

    if (advanced.compressionThreshold < -1) {
      LOGGER.error("Invalid compression threshold {}", advanced.compressionLevel);
      valid = false;
    } else if (advanced.compressionThreshold == 0) {
      LOGGER.warn("ALL packets going through the proxy will be compressed. This will compromise "
          + "throughput and increase CPU usage!");
    }

    for (String entry : advanced.trustedProxies.invalidEntries()) {
      LOGGER.error("Invalid haproxy-protocol-trusted-proxies entry '{}' (expected address or "
          + "address/prefix, at most /8 for IPv4 and /7 for IPv6)", entry);
      valid = false;
    }

    for (String entry : advanced.geyserTrustedProxies.invalidEntries()) {
      LOGGER.error("Invalid geyser-listener-trusted-proxies entry '{}' (expected address or "
          + "address/prefix, at most /8 for IPv4 and /7 for IPv6)", entry);
      valid = false;
    }

    if (!advanced.geyserListener.isEmpty()) {
      try {
        final InetSocketAddress geyser = GeyserListenerAddress.parse(advanced.geyserListener);
        // The same port is refused whatever the addresses: "[::]" and "0.0.0.0" are both wildcards,
        // and a host name in bind may resolve to anything. (--port is only known to the server,
        // which binds this listener first: a clash with it fails the startup.)
        if (AddressUtil.parseAddress(bind).getPort() == geyser.getPort()) {
          LOGGER.error("'geyser-listener' {} uses the same port as 'bind' {}: Geyser needs its own"
              + " port.", advanced.geyserListener, bind);
          valid = false;
        }
      } catch (IllegalArgumentException | IllegalStateException e) {
        LOGGER.error("Invalid geyser-listener '{}' (expected a literal address and a port, host:port"
            + " or [ipv6]:port, never a host name): {}", advanced.geyserListener, e.getMessage());
        valid = false;
      }
    }

    final HandshakeHosts.Mode hostMode = HandshakeHosts.Mode.parse(advanced.getHandshakeHostFilter());
    if (hostMode == null) {
      LOGGER.error("Invalid handshake-host-filter '{}': use off, observe or enforce",
          advanced.getHandshakeHostFilter());
      valid = false;
    } else if (hostMode == HandshakeHosts.Mode.ENFORCE && advanced.getHandshakeAllowedHosts().isEmpty()) {
      // The forced hosts do not count: the shipped file has example ones, and enforce with only
      // those would close every real player.
      LOGGER.error("handshake-host-filter is 'enforce' but handshake-allowed-hosts is empty: it "
          + "would refuse everyone. List the public names (and the address cluster transfers use).");
      valid = false;
    }
    for (String host : advanced.getHandshakeAllowedHosts()) {
      if (HandshakeHosts.normalize(host).isEmpty()) {
        LOGGER.error("Invalid handshake-allowed-hosts entry '{}': expected a host name or an address",
            host);
        valid = false;
      } else if (neverMatches(host)) {
        // The client sends the host without a port, and the comparison is exact.
        LOGGER.warn("handshake-allowed-hosts entry '{}' contains ':', '*' or '/': it will never "
            + "match a handshake host (no port, no wildcard, no network)", host);
      }
    }

    final HandshakeHosts.Mode channelMode =
        HandshakeHosts.Mode.parse(advanced.getPluginChannelFilter());
    if (channelMode == null) {
      LOGGER.error("Invalid plugin-channel-filter '{}': use off, observe or enforce",
          advanced.getPluginChannelFilter());
      valid = false;
    } else if (channelMode == HandshakeHosts.Mode.ENFORCE && advanced.getPluginChannelAllowed().isEmpty()) {
      LOGGER.error("plugin-channel-filter is 'enforce' but plugin-channel-allowed is empty: it "
          + "would drop every client plugin message.");
      valid = false;
    }
    for (String channel : advanced.getPluginChannelAllowed()) {
      if (!PluginChannels.isValidEntry(channel)) {
        LOGGER.error("Invalid plugin-channel-allowed entry '{}': expected namespace:path or "
            + "namespace:*, a star only as the last character", channel);
        valid = false;
      }
    }

    final HandshakeHosts.Mode backendMode =
        HandshakeHosts.Mode.parse(advanced.getBackendAddressFilter());
    if (backendMode == null) {
      LOGGER.error("Invalid backend-address-filter '{}': use off, observe or enforce",
          advanced.getBackendAddressFilter());
      valid = false;
    } else if (backendMode == HandshakeHosts.Mode.ENFORCE
        && advanced.getBackendAllowedNetworks().isEmpty()) {
      // An empty list accepts every address: enforce would look active and filter nothing.
      LOGGER.error("backend-address-filter is 'enforce' but backend-allowed-networks is empty: it "
          + "would filter nothing. List your backend networks (for example [\"127.0.0.1/32\"]).");
      valid = false;
    } else if (backendMode != HandshakeHosts.Mode.OFF && advanced.getBackendAllowedNetworks().isEmpty()) {
      LOGGER.warn("backend-allowed-networks is empty: every backend registered at run time (for "
          + "example by CloudNet) is accepted whatever its address. List your backend networks.");
    }
    for (String entry : getBackendAddresses().invalidEntries()) {
      LOGGER.error("Invalid backend-allowed-networks entry '{}' (expected address or "
          + "address/prefix, at most /8 for IPv4 and /7 for IPv6)", entry);
      valid = false;
    }

    final HandshakeHosts.Mode attackMode = HandshakeHosts.Mode.parse(advanced.getAttackMode());
    if (attackMode == null) {
      LOGGER.error("Invalid attack-mode '{}': use off, observe or enforce", advanced.getAttackMode());
      valid = false;
    } else if (attackMode != HandshakeHosts.Mode.OFF && advanced.attackDurationSeconds < 1) {
      LOGGER.error("Invalid attack-duration-seconds {}: expected at least 1",
          advanced.attackDurationSeconds);
      valid = false;
    }
    if (advanced.attackHandshakeTimeoutMs < 0 || advanced.attackLoginTimeoutMs < 0) {
      LOGGER.error("Invalid attack-handshake-timeout-ms {} or attack-login-timeout-ms {}: use 0 "
          + "to keep the usual deadline or milliseconds >= 1", advanced.attackHandshakeTimeoutMs,
          advanced.attackLoginTimeoutMs);
      valid = false;
    }
    if (advanced.attackConnectionRateLimit < 0) {
      LOGGER.error("Invalid attack-connection-rate-limit {}: use 0 to keep the usual limit or a "
          + "count >= 1", advanced.attackConnectionRateLimit);
      valid = false;
    }
    if (attackMode != null && attackMode != HandshakeHosts.Mode.OFF) {
      if (advanced.attackKnownSourcesMax < 1 || advanced.attackKnownSourcesTtlHours < 1
          || advanced.attackKnownSourcesSaveSeconds < 1) {
        LOGGER.error("Invalid attack-known-sources-max {}, attack-known-sources-ttl-hours {} or "
            + "attack-known-sources-save-seconds {}: each must be at least 1",
            advanced.attackKnownSourcesMax, advanced.attackKnownSourcesTtlHours,
            advanced.attackKnownSourcesSaveSeconds);
        valid = false;
      }
      if (advanced.attackKnownSourcesFile.isBlank()) {
        LOGGER.error("Invalid attack-known-sources-file: expected a file name");
        valid = false;
      }
      if (advanced.attackKnownSourceMinPlaySeconds < 0 || advanced.attackKnownSourceMaxPerAccount < 1) {
        LOGGER.error("Invalid attack-known-source-min-play-seconds {} or "
            + "attack-known-source-max-per-account {}: expected at least 0 and at least 1",
            advanced.attackKnownSourceMinPlaySeconds, advanced.attackKnownSourceMaxPerAccount);
        valid = false;
      }
    }
    if (advanced.attackTriggerCount < 0 || advanced.attackTriggerCount == 1) {
      // A count of networks: 1 would let a single client switch the mode on.
      LOGGER.error("Invalid attack-trigger-count {}: use 0 for no automatic switch or a count of "
          + "distinct networks >= 2", advanced.attackTriggerCount);
      valid = false;
    } else if (advanced.attackTriggerCount > 0 && advanced.attackTriggerWindowSeconds < 1) {
      LOGGER.error("Invalid attack-trigger-window-seconds {}: expected at least 1",
          advanced.attackTriggerWindowSeconds);
      valid = false;
    }

    if (advanced.connectionRateLimit < 0) {
      LOGGER.error("Invalid connection-rate-limit {}: use 0 to disable or a count >= 1",
          advanced.connectionRateLimit);
      valid = false;
    } else if (advanced.connectionRateLimit > 0 && advanced.connectionRateWindowMs < 1) {
      LOGGER.error("Invalid connection-rate-window-ms {}: expected at least 1",
          advanced.connectionRateWindowMs);
      valid = false;
    }
    for (String entry : advanced.connectionRateExemptNetworks.invalidEntries()) {
      LOGGER.error("Invalid connection-rate-exempt entry '{}' (expected address or "
          + "address/prefix, at most /8 for IPv4 and /7 for IPv6)", entry);
      valid = false;
    }
    if (advanced.handshakeTimeoutMs < 0) {
      LOGGER.error("Invalid handshake-timeout-ms {}: use 0 to disable or milliseconds >= 1",
          advanced.handshakeTimeoutMs);
      valid = false;
    } else if (advanced.handshakeTimeoutMs > 0 && advanced.handshakeTimeoutMs >= advanced.readTimeout) {
      LOGGER.warn("handshake-timeout-ms {} is not below read-timeout {}: it will never fire first",
          advanced.handshakeTimeoutMs, advanced.readTimeout);
    }

    valid &= observability.validate();

    if (advanced.loginRatelimit < 0) {
      LOGGER.error("Invalid login ratelimit {}ms", advanced.loginRatelimit);
      valid = false;
    }

    // -1 is the documented "off"; the comparison also refuses NaN.
    if (!(advanced.statusCacheTtl >= 0) && advanced.statusCacheTtl != STATUS_CACHE_OFF) {
      LOGGER.error("Invalid status-cache-ttl {}: use seconds >= 0, or -1 to disable",
          advanced.statusCacheTtl);
      valid = false;
    }

    // 0 turns the breaker off; the window and the delay only matter while it is on.
    if (advanced.backendCircuitFailures < 0) {
      LOGGER.error("Invalid backend-circuit-failures {}: use 0 to disable or a count >= 1",
          advanced.backendCircuitFailures);
      valid = false;
    } else if (advanced.backendCircuitFailures > 0
        && (advanced.backendCircuitWindowSeconds < 1 || advanced.backendCircuitOpenSeconds < 1)) {
      LOGGER.error("Invalid backend-circuit-window-seconds {} or backend-circuit-open-seconds {}: "
          + "both must be >= 1", advanced.backendCircuitWindowSeconds,
          advanced.backendCircuitOpenSeconds);
      valid = false;
    }

    if (advanced.commandRateLimit < 0) {
      LOGGER.error("Invalid command rate limit {}", advanced.commandRateLimit);
      valid = false;
    }

    if (!Redis.LOGIN_CHECK_DENY.equals(getRedis().loginCheckFailure)
        && !Redis.LOGIN_CHECK_ALLOW.equals(getRedis().loginCheckFailure)) {
      LOGGER.error("Invalid redis.login-check-failure '{}': use \"deny\" or \"allow\"",
          getRedis().loginCheckFailure);
      valid = false;
    }

    // The cluster hands players to sibling proxies with transferToHost (/transfer, shutdown); a
    // sibling that refuses transfers kicks them instead. Each proxy only knows its own setting.
    if (getRedis().isEnabled() && !isAcceptTransfers()) {
      LOGGER.warn("Redis cluster is enabled but accepts-transfers is false: players sent to this "
          + "proxy by a sibling (/transfer, proxy shutdown) will be kicked. Set "
          + "advanced.accepts-transfers = true on every proxy of the cluster.");
    }

    loadFavicon();

    return valid;
  }

  private void loadFavicon() {
    Path faviconPath = Path.of("server-icon.png");
    if (Files.exists(faviconPath)) {
      try {
        this.favicon = Favicon.create(faviconPath);
      } catch (Exception e) {
        LOGGER.info("Unable to load your server-icon.png, continuing without it.", e);
      }
    }
  }

  public InetSocketAddress getBind() {
    return AddressUtil.parseAndResolveAddress(bind);
  }

  @Override
  public boolean isQueryEnabled() {
    return query.isQueryEnabled();
  }

  @Override
  public int getQueryPort() {
    return query.getQueryPort();
  }

  @Override
  public String getQueryMap() {
    return query.getQueryMap();
  }

  @Override
  public boolean shouldQueryShowPlugins() {
    return query.shouldQueryShowPlugins();
  }

  @Override
  public Component getMotd() {
    if (motdAsComponent == null) {
      motdAsComponent = MotdRenderer.render(motdLine1, motdLine2, motdWidth);
    }
    return motdAsComponent;
  }

  /**
   * Returns the MOTD as plain text, without the space padding used for alignment.
   *
   * @return the plain text MOTD
   */
  public String getPlainMotd() {
    final String first = MotdRenderer.renderPlain(motdLine1);
    if (motdLine2 == null || motdLine2.isEmpty()) {
      return first;
    }
    return first + "\n" + MotdRenderer.renderPlain(motdLine2);
  }

  @Override
  public List<Component> getMotdHover() {
    if (motdHoverComponents == null) {
      motdHoverComponents = motdHover.stream()
          // Fix for Fast Server Pings < 1.0.8 showing "Anonymous Players" on an empty line.
          // See https://github.com/vansencool/FastServerPings/issues/8
          // May be removed after a while.
          .map(s -> s.isEmpty() ? " " : s)
          .map(MiniMessage.miniMessage()::deserialize)
          .toList();
    }

    return motdHoverComponents;
  }

  @Override
  public int getShowMaxPlayers() {
    return showMaxPlayers;
  }

  @Override
  public boolean isOnlineMode() {
    return onlineMode;
  }

  @Override
  public boolean doesPreventChatReports() {
    return preventsChatReports;
  }

  @Override
  public boolean shouldPreventClientProxyConnections() {
    return preventClientProxyConnections;
  }

  public PlayerInfoForwarding getPlayerInfoForwardingMode() {
    return playerInfoForwardingMode;
  }

  public byte[] getForwardingSecret() {
    return forwardingSecret.clone();
  }

  @SuppressWarnings("removal")
  @Override
  public Map<String, String> getServers() {
    Map<String, String> serverAddresses = new HashMap<>();
    getBackendServers().forEach((k, v) -> serverAddresses.put(k, v.address()));
    return serverAddresses;
  }

  @Override
  public Map<String, BackendServerConfig> getBackendServers() {
    return servers.getBackendServers();
  }

  @Override
  public List<String> getAttemptConnectionOrder() {
    return servers.getAttemptConnectionOrder();
  }

  /**
   * Returns the map of custom command aliases configured in the proxy.
   *
   * <p>These aliases are used to redirect alternate command strings to existing proxy commands.
   *
   * @return a map of command names to their associated aliases
   */
  public Map<String, List<String>> getCommandAliases() {
    return commandAliases.getAliases();
  }

  /**
   * Returns the map of proxy command aliases configured in the proxy.
   *
   * <p>These aliases create new commands that execute other commands when invoked.
   * Similar to Bukkit's commands.yml functionality.
   *
   * @return a map of command names to their associated command executions
   */
  public Map<String, List<String>> getProxyCommandAliases() {
    return proxyCommandAliases.getAliases();
  }

  @Override
  public Map<String, List<String>> getForcedHosts() {
    return forcedHosts.getForcedHosts();
  }

  @Override
  public boolean isForcedHostAsFallback() {
    return forcedHosts.isForcedHostAsFallback();
  }

  @Override
  public int getCompressionThreshold() {
    return advanced.getCompressionThreshold();
  }

  @Override
  public int getCompressionLevel() {
    return advanced.getCompressionLevel();
  }

  @Override
  public int getLoginRatelimit() {
    return advanced.getLoginRatelimit();
  }

  @Override
  public Optional<Favicon> getFavicon() {
    return Optional.ofNullable(favicon);
  }

  @Override
  public boolean isAnnounceForge() {
    return announceForge;
  }

  @Override
  public int getConnectTimeout() {
    return advanced.getConnectionTimeout();
  }

  /**
   * Returns whether the <code>/server</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isServerEnabled() {
    return commands.isServerEnabled();
  }

  /**
   * Returns whether the <code>/alert</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isAlertEnabled() {
    return commands.isAlertEnabled();
  }

  /**
   * Returns whether the <code>/alertraw</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isAlertRawEnabled() {
    return commands.isAlertRawEnabled();
  }

  /**
   * Returns whether the <code>/find</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isFindEnabled() {
    return commands.isFindEnabled();
  }

  /**
   * Returns whether the <code>/gkick</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isGkickEnabled() {
    return commands.isGkickEnabled();
  }

  /**
   * Returns whether the <code>/gip</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isGipEnabled() {
    return commands.isGipEnabled();
  }

  /**
   * Returns whether the <code>/transfer</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isTransferEnabled() {
    return commands.isTransferEnabled();
  }

  /**
   * Returns whether the <code>/glist</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isGlistEnabled() {
    return commands.isGlistEnabled();
  }

  /**
   * Returns whether the <code>/plist</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isPlistEnabled() {
    return commands.isPlistEnabled();
  }

  /**
   * Returns whether the <code>/hub</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isHubEnabled() {
    return commands.isHubEnabled();
  }

  /**
   * Returns whether the <code>/ping</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isPingEnabled() {
    return commands.isPingEnabled();
  }

  /**
   * Returns whether the <code>/send</code> command is enabled.
   *
   * @return {@code true} if enabled
   */
  public boolean isSendEnabled() {
    return commands.isSendEnabled();
  }

  /**
   * Returns whether command usage should override the default <code>/server</code> help.
   *
   * @return {@code true} if overridden
   */
  public boolean isOverrideServerCommandUsage() {
    return commands.isOverrideServerCommandUsage();
  }

  @Override
  public int getReadTimeout() {
    return advanced.getReadTimeout();
  }

  @Override
  public int getCommandRatelimit() {
    return advanced.getCommandRateLimit();
  }

  @Override
  public int getTabCompleteRatelimit() {
    return advanced.getTabCompleteRateLimit();
  }

  @Override
  public int getKickAfterRateLimitedTabCompletes() {
    return advanced.getKickAfterRateLimitedTabCompletes();
  }

  @Override
  public boolean isForwardCommandsIfRateLimited() {
    return advanced.isForwardCommandsIfRateLimited();
  }

  @Override
  public int getKickAfterRateLimitedCommands() {
    return advanced.getKickAfterRateLimitedCommands();
  }

  public boolean isProxyProtocol() {
    return advanced.isProxyProtocol();
  }

  public void setProxyProtocol(final boolean proxyProtocol) {
    advanced.setProxyProtocol(proxyProtocol);
  }

  public TrustedProxies getProxyProtocolTrustedProxies() {
    return advanced.getTrustedProxies();
  }

  /**
   * The handshake host policy: {@code handshake-allowed-hosts} plus every forced host. An
   * unreadable mode reads as off ({@link #validate()} refuses it before it is used).
   *
   * @return the policy
   */
  public HandshakeHosts getHandshakeHosts() {
    final HandshakeHosts.Mode mode = HandshakeHosts.Mode.parse(advanced.getHandshakeHostFilter());
    return HandshakeHosts.of(mode == null ? HandshakeHosts.Mode.OFF : mode,
        advanced.getHandshakeAllowedHosts(), forcedHosts.getForcedHosts().keySet());
  }

  /**
   * The plugin channels a client may use. An unreadable mode reads as off ({@link #validate()}
   * refuses it before it is used).
   *
   * @return the policy
   */
  public PluginChannels getPluginChannels() {
    final HandshakeHosts.Mode mode = HandshakeHosts.Mode.parse(advanced.getPluginChannelFilter());
    return PluginChannels.of(mode == null ? HandshakeHosts.Mode.OFF : mode,
        advanced.getPluginChannelAllowed());
  }

  /**
   * The networks a backend registered at run time may live in. An unreadable mode reads as off
   * ({@link #validate()} refuses it before it is used).
   *
   * @return the policy
   */
  public BackendAddresses getBackendAddresses() {
    final HandshakeHosts.Mode mode = HandshakeHosts.Mode.parse(advanced.getBackendAddressFilter());
    return BackendAddresses.of(mode == null ? HandshakeHosts.Mode.OFF : mode,
        advanced.getBackendAllowedNetworks());
  }

  /**
   * The checks made before the handshake, as configured: host list, connection limit, deadline.
   *
   * @param stats the counters to feed, owned by the server so that a reload keeps them
   * @return a new set of checks (the connection counts start from zero)
   */
  public ConnectionAdmission createConnectionAdmission(final AdmissionStats stats,
      final AttackMode attackMode) {
    final Ratelimiter<InetAddress> usual = Ratelimiters.createWindowed(
        advanced.getConnectionRateLimit(), advanced.getConnectionRateWindowMs(),
        MAX_RATE_LIMITED_SOURCES);
    // The same instance when the attack limit is 0: the usual limit stays, its counts included.
    // The window is clamped: validate() only checks it while the usual limit is on.
    final Ratelimiter<InetAddress> tightened = advanced.getAttackConnectionRateLimit() <= 0 ? usual
        : Ratelimiters.createWindowed(advanced.getAttackConnectionRateLimit(),
            Math.max(1, advanced.getConnectionRateWindowMs()), MAX_RATE_LIMITED_SOURCES);
    return new ConnectionAdmission(getHandshakeHosts(), getPluginChannels(), getBackendAddresses(),
        usual, tightened, advanced.getConnectionRateExemptNetworks(),
        advanced.getHandshakeTimeoutMs(), stats, attackMode);
  }

  /**
   * The attack mode keys. An unreadable mode reads as off ({@link #validate()} refuses it before it
   * is used).
   *
   * @return the settings the attack mode is configured with
   */
  public AttackModeSettings getAttackModeSettings() {
    final HandshakeHosts.Mode mode = HandshakeHosts.Mode.parse(advanced.getAttackMode());
    return new AttackModeSettings(mode == null ? HandshakeHosts.Mode.OFF : mode,
        advanced.getAttackTriggerCount(), advanced.getAttackTriggerWindowSeconds() * 1_000L,
        advanced.getAttackDurationSeconds() * 1_000L, advanced.getAttackHandshakeTimeoutMs(),
        advanced.getAttackLoginTimeoutMs(), advanced.getAttackConnectionRateLimit(),
        advanced.isAttackKnownSourcesOnly(), advanced.getAttackKnownSourcesMax(),
        advanced.getAttackKnownSourcesTtlHours() * 3_600_000L,
        advanced.getAttackKnownSourceMinPlaySeconds() * 1_000L,
        advanced.getAttackKnownSourceMaxPerAccount());
  }

  /**
   * Where the attack mode saves its known sources.
   *
   * @return the file name as written, relative to the proxy's directory unless absolute
   */
  public String getAttackKnownSourcesFile() {
    return advanced.getAttackKnownSourcesFile();
  }

  /**
   * How often the known sources are saved, when they changed.
   *
   * @return seconds between two saves
   */
  public int getAttackKnownSourcesSaveSeconds() {
    return advanced.getAttackKnownSourcesSaveSeconds();
  }

  /**
   * The Geyser listener, always behind the PROXY protocol.
   *
   * @return its address, or empty when {@code advanced.geyser-listener} is not set
   * @throws IllegalArgumentException if the value is invalid (what {@link #validate()} refuses)
   */
  public Optional<InetSocketAddress> getGeyserListener() {
    final String value = advanced.getGeyserListener();
    return value.isEmpty() ? Optional.empty() : Optional.of(GeyserListenerAddress.parse(value));
  }

  /**
   * The sources allowed to send a PROXY header to the Geyser listener, a list of its own so that a
   * compromised backend in a private range cannot claim the Geyser origin.
   *
   * @return the trusted sources, loopback only by default
   */
  public TrustedProxies getGeyserListenerTrustedProxies() {
    return advanced.getGeyserTrustedProxies();
  }

  public boolean useTcpFastOpen() {
    return advanced.isTcpFastOpen();
  }

  public Metrics getMetrics() {
    return metrics;
  }

  public Observability getObservability() {
    return observability;
  }

  public PingPassthroughMode getPingPassthrough() {
    return pingPassthrough;
  }

  public boolean getSamplePlayersInPing() {
    return samplePlayersInPing;
  }

  public boolean isPlayerAddressLoggingEnabled() {
    return enablePlayerAddressLogging;
  }

  public boolean isBungeePluginChannelEnabled() {
    return advanced.isBungeePluginMessageChannel();
  }

  public boolean isShowPingRequests() {
    return advanced.isShowPingRequests();
  }

  public boolean isFailoverOnUnexpectedServerDisconnect() {
    return advanced.isFailoverOnUnexpectedServerDisconnect();
  }

  public boolean isAnnounceProxyCommands() {
    return advanced.isAnnounceProxyCommands();
  }

  public boolean isLogCommandExecutions() {
    return advanced.isLogCommandExecutions();
  }

  @SuppressWarnings("BooleanMethodIsAlwaysInverted")
  public boolean isAcceptTransfers() {
    return this.advanced.isAcceptTransfers();
  }

  /**
   * Returns whether illegal characters are allowed in chat messages.
   *
   * @return {@code true} if illegal characters are allowed
   */
  public boolean isAllowIllegalCharactersInChat() {
    return advanced.isAllowIllegalCharactersInChat();
  }

  /**
   * Gets the server brand string shown to clients.
   *
   * @return the processed server brand string
   */
  public String getServerBrand() {
    return advanced.getServerBrand();
  }

  /**
   * Gets the fallback version string shown to clients if no backend responds.
   *
   * @return the fallback version string
   */
  public String getFallbackVersionPing() {
    return advanced.getFallbackVersionPing();
  }

  /**
   * Returns whether the proxy always uses the fallback version ping.
   *
   * @return {@code true} if fallback version ping is always used
   */
  public boolean getAlwaysFallBackPing() {
    return advanced.getAlwaysFallBackPing();
  }

  /**
   * Gets the custom proxy brand name shown to players.
   *
   * @return the proxy brand name
   */
  public String getProxyBrandCustom() {
    return advanced.getProxyBrandCustom();
  }

  /**
   * Gets the custom backend brand name shown to players.
   *
   * @return the backend brand name
   */
  public String getBackendBrandCustom() {
    return advanced.getBackendBrandCustom();
  }

  /**
   * Returns how long, in seconds, a status ping response is kept; zero or less means not at all.
   *
   * @return the status cache time to live
   */
  public double getStatusCacheTtl() {
    return advanced.getStatusCacheTtl();
  }

  /**
   * Returns how many failed connections to a backend, within the window, make routing avoid it;
   * zero turns the passive circuit breaker off.
   *
   * @return the failure count that opens a backend's circuit
   */
  public int getBackendCircuitFailures() {
    return advanced.backendCircuitFailures;
  }

  /**
   * Returns the span, in seconds, in which failed connections to a backend are counted.
   *
   * @return the circuit breaker window
   */
  public int getBackendCircuitWindowSeconds() {
    return advanced.backendCircuitWindowSeconds;
  }

  /**
   * Returns how long, in seconds, routing avoids a backend whose circuit opened.
   *
   * @return the open delay of the circuit breaker
   */
  public int getBackendCircuitOpenSeconds() {
    return advanced.backendCircuitOpenSeconds;
  }

  /**
   * Gets the dynamic fallback filter mode configured for server selection.
   *
   * @return the fallback filter identifier
   */
  public DynamicFallbackFilter getDynamicFallbackFilter() {
    return servers.getDynamicFallbackFilter();
  }

  public boolean isForceKeyAuthentication() {
    return forceKeyAuthentication;
  }

  public boolean isEnableReusePort() {
    return advanced.isEnableReusePort();
  }

  public PacketLimiterConfig getPacketLimiterConfig() {
    return packetLimiterConfig;
  }

  /**
   * Gets the Redis configuration block.
   *
   * @return the {@link Redis} configuration
   */
  public @NotNull Redis getRedis() {
    return redis;
  }

  /**
   * Gets the PostgreSQL configuration block.
   *
   * @return the {@link Postgres} configuration, or {@code null} if not enabled
   */
  public @Nullable Postgres getPostgres() {
    return postgres;
  }

  /**
   * Gets the Queue configuration block.
   *
   * @return the {@link Queue} configuration
   */
  public @NotNull Queue getQueue() {
    return queue;
  }

  /**
   * Gets the Security configuration block.
   *
   * <p>This block controls anti-decompression-bomb protection and other network-layer security
   * safeguards.</p>
   *
   * @return the {@link Security} configuration
   */
  public @NotNull Security getSecurity() {
    return security;
  }

  /**
   * Gets the slash command mappings to backend server lists.
   *
   * @return a map of slash command aliases and corresponding server targets
   */
  public Map<String, List<String>> getSlashServers() {
    return slashServers;
  }

  /**
   * Gets the configured server links shown to players.
   *
   * @return a map of link scope names to {@link ServerLink} entries
   */
  public Map<String, List<ServerLink>> getServerLinks() {
    return serverLinks;
  }

  /**
   * Gets the list of proxy addresses configured for load balancing.
   *
   * @return a list of {@link ProxyAddress} entries
   */
  public List<ProxyAddress> getProxyAddresses() {
    return proxyAddresses;
  }

  /**
   * Gets the dynamic proxy filter strategy mode.
   *
   * @return the configured dynamic proxy filter
   */
  public DynamicProxyFilterMode getDynamicProxyFilter() {
    return this.dynamicProxyFilter;
  }

  /**
   * Gets all server links scoped to the provided server name, including global ones.
   *
   * @param serverName the backend server name (e.g., "lobby")
   * @return a list of {@link ServerLink} visible to players on that server
   */
  public List<ServerLink> getServerLinksFor(final String serverName) {
    List<ServerLink> result = new ArrayList<>();

    for (Map.Entry<String, List<ServerLink>> entry : this.serverLinks.entrySet()) {
      String scope = entry.getKey();
      if ("all".equalsIgnoreCase(scope) || serverName.equalsIgnoreCase(scope)) {
        result.addAll(entry.getValue());
      }
    }

    return result;
  }

  @Override
  public String toString() {
    return MoreObjects.toStringHelper(this)
        .add("bind", bind)
        .add("motdLine1", motdLine1)
        .add("motdLine2", motdLine2)
        .add("motdHover", motdHover)
        .add("showMaxPlayers", showMaxPlayers)
        .add("onlineMode", onlineMode)
        .add("playerInfoForwardingMode", playerInfoForwardingMode)
        .add("forwardingSecret", forwardingSecret)
        .add("announceForge", announceForge)
        .add("servers", servers)
        .add("forcedHosts", forcedHosts)
        .add("commands", commands)
        .add("advanced", advanced)
        .add("query", query)
        .add("redis", redis)
        .add("queue", queue)
        .add("favicon", favicon)
        .add("enablePlayerAddressLogging", enablePlayerAddressLogging)
        .add("forceKeyAuthentication", forceKeyAuthentication)
        .add("packetLimiterConfig", packetLimiterConfig)
        .add("logPlayerConnections", logPlayerConnections)
        .add("logPlayerDisconnections", logPlayerDisconnections)
        .add("logOfflineConnections", logOfflineConnections)
        .add("disableForge", disableForge)
        .add("enforceChatSigning", enforceChatSigning)
        .add("preventsChatReports", preventsChatReports)
        .add("translateHeaderFooter", translateHeaderFooter)
        .add("logMinimumVersion", logMinimumVersion)
        .add("minimumVersion", minimumVersion)
        .add("slashServers", slashServers)
        .toString();
  }

  public static VelocityConfiguration read(final Path path) throws IOException {
    URL defaultConfigLocation = VelocityConfiguration.class.getClassLoader()
        .getResource("default-velocity.toml");
    if (defaultConfigLocation == null) {
      throw new RuntimeException("Default configuration file does not exist.");
    }

    // Explicitly create the default configuration file if it does not exist. This
    // ensures a complete file is present before it is written to the disk.
    if (Files.notExists(path)) {
      try (InputStream in = defaultConfigLocation.openStream()) {
        Files.copy(in, path);
      } catch (IOException e) {
        throw new RuntimeException("Failed to create default configuration file at " + path + ".", e);
      }
    }

    // Create the forwarding-secret file on first-time startup if it doesn't exist.
    final Path defaultForwardingSecretPath = Path.of("forwarding.secret");
    if (Files.notExists(path) && Files.notExists(defaultForwardingSecretPath)) {
      Files.writeString(defaultForwardingSecretPath, generateRandomString(12));
    }

    try (CommentedFileConfig config = CommentedFileConfig.builder(path)
            .defaultData(defaultConfigLocation)
            .autosave()
            .preserveInsertionOrder()
            .sync()
            .build()) {
      config.load();

      final List<ConfigurationMigration> migrations = new ArrayList<>(List.of(
          new ForwardingMigration(),
          new KeyAuthenticationMigration(),
          new MotdMigration(),
          new MiniMessageTranslationsMigration(),
          new TransferIntegrationMigration(),
          // BTC: MotdAlignmentMigration gates on its own keys, not on config-version, so it cannot
          // collide with the upstream 2.8 PacketLimiterMigration (which only adds missing keys).
          new MotdAlignmentMigration(),
          new PacketLimiterMigration(),
          // Must stay last among version migrations: bumps config-version to 2.9.
          new PingPassthroughMigration()
      ));

      migrations.addAll(BtcConfigMigrations.createBtcMigrations());

      for (final ConfigurationMigration migration : migrations) {
        if (migration.shouldMigrate(config)) {
          migration.migrate(config, LOGGER);
        }
      }

      // After the migrations: before them, keys a migration is about to add were reported missing.
      try {
        ConfigDetector detector = new ConfigDetector(LOGGER);
        ConfigDetector.ConfigAnalysis analysis = detector.analyzeConfiguration(path);

        if (!analysis.missingOptions().isEmpty()) {
          LOGGER.warn("Missing configuration options: {}", String.join(", ", analysis.missingOptions()));
          LOGGER.warn("Run /velocity configcheck for full details");
        }
      } catch (IOException e) {
        LOGGER.debug("Could not perform configuration check during configuration loading", e);
      }

      String forwardingSecretString = System.getenv().getOrDefault(
          "VELOCITY_FORWARDING_SECRET", "");
      if (forwardingSecretString.isBlank()) {
        final String forwardSecretFile = config.get("forwarding-secret-file");
        final Path secretPath = forwardSecretFile == null
            ? defaultForwardingSecretPath
            : Path.of(forwardSecretFile);
        if (Files.exists(secretPath)) {
          if (Files.isRegularFile(secretPath)) {
            forwardingSecretString = String.join("", Files.readAllLines(secretPath));
          } else {
            throw new RuntimeException(
                "The file " + forwardSecretFile + " is not a valid file or it is a directory.");
          }
        } else {
          Files.createFile(secretPath);
          Files.writeString(secretPath, forwardingSecretString = generateRandomString(12), StandardCharsets.UTF_8);
          LOGGER.info("The forwarding-secret-file does not exist. A new file has been created at {}", forwardSecretFile);
        }
      }

      final byte[] forwardingSecret = forwardingSecretString.getBytes(StandardCharsets.UTF_8);

      // Read MOTD from dedicated [motd] section, with fallback to legacy root-level keys.
      // Alignment is expressed inline with the <left>/<center>/<right> tags, see MotdRenderer.
      final Object motdRaw = config.get("motd");
      final String motdLine1;
      final String motdLine2;
      final int motdWidth;
      final List<String> motdHover;

      if (motdRaw instanceof CommentedConfig motdConfig && !motdConfig.valueMap().isEmpty()) {
        // New [motd] section format
        motdLine1 = motdConfig.getOrElse("motd-line1", "<aqua>BTC Proxy Core");
        motdLine2 = motdConfig.getOrElse("motd-line2", "<yellow>Modern Minecraft 26.3 Only");
        motdWidth = motdConfig.getIntOrElse("motd-width", MotdRenderer.DEFAULT_MOTD_WIDTH);
        motdHover = motdConfig.getOrElse("motd-hover", new ArrayList<>());
      } else if (config.contains("motd-line1")) {
        // New root-level MOTD keys (backward compat with new default config)
        motdLine1 = config.getOrElse("motd-line1", "<aqua>BTC Proxy Core");
        motdLine2 = config.getOrElse("motd-line2", "<yellow>Modern Minecraft 26.3 Only");
        motdWidth = config.getIntOrElse("motd-width", MotdRenderer.DEFAULT_MOTD_WIDTH);
        motdHover = config.getOrElse("motd-hover", new ArrayList<>());
      } else {
        // Legacy flat motd key for backward compatibility
        String legacyMotd = config.getOrElse("motd", "<aqua>BTC Proxy Core");
        motdLine1 = legacyMotd;
        motdLine2 = "";
        motdWidth = config.getIntOrElse("motd-width", MotdRenderer.DEFAULT_MOTD_WIDTH);
        motdHover = config.getOrElse("motd-hover", new ArrayList<>());
      }

      // Read the rest of the config
      final CommentedConfig serversConfig = config.get("servers");
      final CommentedConfig forcedHostsConfig = config.get("forced-hosts");
      final CommentedConfig commandAliasesConfig = config.get("command-aliases");
      final CommentedConfig proxyCommandAliasesConfig = config.get("proxy-command-aliases");
      final CommentedConfig commandsConfig = config.get("commands");
      final CommentedConfig advancedConfig = config.get("advanced");
      final CommentedConfig queryConfig = config.get("query");
      final CommentedConfig metricsConfig = config.get("metrics");
      final CommentedConfig observabilityConfig = config.get("observability");
      final CommentedConfig redisConfig = config.get("redis");
      final CommentedConfig postgresConfig = config.get("postgresql");
      final CommentedConfig queueConfig = config.get("queue");
      final CommentedConfig securityConfig = config.get("security");
      final CommentedConfig serverLinksConfig = config.get("server-links");
      final CommentedConfig proxyAddressesConfig = config.get("proxy-addresses");
      final PlayerInfoForwarding forwardingMode = config.getEnumOrElse(
              "player-info-forwarding-mode", PlayerInfoForwarding.NONE);
      final PingPassthroughMode pingPassthroughMode = PingPassthroughMode.fromConfig(config.get("ping-passthrough"));
      final boolean samplePlayersInPing = config.getOrElse("sample-players-in-ping", false);
      final String bind = config.getOrElse("bind", "0.0.0.0:25565");
      final int maxPlayers = config.getIntOrElse("show-max-players", 500);
      final boolean onlineMode = config.getOrElse("online-mode", true);
      final boolean forceKeyAuthentication = config.getOrElse("force-key-authentication", true);
      final boolean announceForge = config.getOrElse("announce-forge", true);
      final boolean preventClientProxyConnections = config.getOrElse(
              "prevent-client-proxy-connections", false);
      final boolean kickExisting = config.getOrElse("kick-existing-players", false);
      final boolean kickExistingCheckIp = config.getOrElse("kick-existing-players-check-ip", false);
      final boolean enablePlayerAddressLogging = config.getOrElse(
              "enable-player-address-logging", true);
      final PacketLimiterConfig packetLimiterConfig = PacketLimiterConfig.fromConfig(config.get("packet-limiter"));
      final boolean logPlayerConnections = config.getOrElse(
              "log-player-connections", true);
      final boolean logPlayerDisconnections = config.getOrElse(
              "log-player-disconnections", true);
      final boolean logOfflineConnections = config.getOrElse(
              "log-offline-connections", true);
      final boolean disableForge = config.getOrElse("disable-forge", false);
      final boolean enforceChatSigning = config.getOrElse(
              "enforce-chat-signing", false);
      final boolean preventsChatReports = config.getOrElse(
              "prevents-chat-reports", false);
      final boolean translateHeaderFooter = config.getOrElse(
              "translate-header-footer", true);
      final boolean logMinimumVersion = config.getOrElse(
              "log-minimum-version", false);
      final String minimumVersion = config.getOrElse("minimum-version", "26.3");
      final String maximumVersion = config.getOrElse("maximum-version", UNBOUNDED);
      final CommentedConfig slashServersConfig = config.getOrElse("slash-servers", (CommentedConfig) null);
      final Map<String, List<String>> slashServers = new HashMap<>();
      if (slashServersConfig != null) {
        for (UnmodifiableConfig.Entry entry : slashServersConfig.entrySet()) {
          if (entry.getValue() instanceof String) {
            slashServers.put(entry.getKey(), ImmutableList.of(entry.getValue()));
          } else if (entry.getValue() instanceof List) {
            @SuppressWarnings("unchecked")
            List<String> value = ImmutableList.copyOf((List<String>) entry.getValue());
            slashServers.put(entry.getKey(), value);
          } else {
            LOGGER.warn("Invalid value of type {} in slash servers!", entry.getValue().getClass());
          }
        }
      }

      final Map<String, List<ServerLink>> links = new HashMap<>();
      if (serverLinksConfig != null) {
        for (CommentedConfig.Entry entry : serverLinksConfig.entrySet()) {
          CommentedConfig link = entry.getValue();
          String label = link.get("label");
          String url = link.get("link");
          Object serverName = link.get("server");
          if (!(serverName instanceof List<?> serverList)) {
            LOGGER.warn("Invalid 'server' value for server-link '{}'. Expected a list of servers like \"factions\" or \"minigames\"", entry.getKey());
            continue;
          }

          List<String> scopes = serverList.stream()
              .filter(Objects::nonNull)
              .map(Object::toString)
              .map(String::trim)
              .toList();

          if (label != null && url != null) {
            for (String scope : scopes) {
              links.computeIfAbsent(scope, s -> new ArrayList<>())
                  .add(ServerLink.serverLink(MiniMessage.miniMessage().deserialize(label), url));
            }
          }
        }
      }

      DynamicProxyFilterMode filter = DynamicProxyFilterMode.MOST_EMPTY;
      List<ProxyAddress> addresses = new ArrayList<>();
      if (proxyAddressesConfig != null) {
        filter = proxyAddressesConfig.getEnumOrElse("dynamic-proxy-filter", filter);

        for (CommentedConfig.Entry entry : proxyAddressesConfig.entrySet()) {
          if (entry.getKey().equalsIgnoreCase("dynamic-proxy-filter")) {
            continue;
          }

          CommentedConfig link = entry.getValue();
          addresses.add(new ProxyAddress(link.get("proxy-id"),
              link.get("ip"),
              link.get("port")));
        }
      }

      // Throw an exception if the forwarding-secret file is empty and the proxy is using a
      // forwarding mode that requires it.
      if (forwardingSecret.length == 0
              && (forwardingMode == PlayerInfoForwarding.MODERN
              || forwardingMode == PlayerInfoForwarding.BUNGEEGUARD)) {
        throw new RuntimeException("The forwarding-secret file must not be empty.");
      }

      return new VelocityConfiguration(
          bind,
          motdLine1,
          motdLine2,
          motdWidth,
          motdHover,
          maxPlayers,
          onlineMode,
          preventClientProxyConnections,
          announceForge,
          forwardingMode,
          forwardingSecret,
          kickExisting,
          kickExistingCheckIp,
          pingPassthroughMode,
          samplePlayersInPing,
          enablePlayerAddressLogging,
          new Servers(serversConfig),
          new ForcedHosts(forcedHostsConfig),
          new CommandAliases(commandAliasesConfig),
          new ProxyCommandAliases(proxyCommandAliasesConfig),
          new Commands(commandsConfig),
          new Advanced(advancedConfig),
          new Query(queryConfig),
          new Metrics(metricsConfig),
          new Observability(observabilityConfig),
          forceKeyAuthentication,
          packetLimiterConfig,
          logPlayerConnections,
          logPlayerDisconnections,
          logOfflineConnections,
          disableForge,
          enforceChatSigning,
          preventsChatReports,
          translateHeaderFooter,
          logMinimumVersion,
          minimumVersion,
          maximumVersion,
          new Redis(redisConfig),
          new Postgres(postgresConfig),
          new Queue(queueConfig),
          new Security(securityConfig),
          slashServers,
          links,
          addresses,
          filter
      );
    }
  }

  /**
   * Generates a Random String.
   *
   * @param length the required string size.
   * @return a new random string.
   */
  public static String generateRandomString(final int length) {
    final String chars = "AaBbCcDdEeFfGgHhIiJjKkLlMmNnOoPpQqRrSsTtUuVvWwXxYyZz1234567890";
    final StringBuilder builder = new StringBuilder();
    final Random rnd = new SecureRandom();
    for (int i = 0; i < length; i++) {
      builder.append(chars.charAt(rnd.nextInt(chars.length())));
    }

    return builder.toString();
  }

  /**
   * Determines whether Velocity should kick any existing player session that shares a UUID with
   * an incoming connection, allowing the new connection to take over.
   *
   * <p>Works in both online and offline mode. In offline mode the UUID is derived from the
   * username, so this setting is unsafe unless {@link #isKickExistingPlayersCheckIp()} is also
   * enabled to restrict kicks to same-IP reconnects.
   *
   * @return true if existing players with matching UUIDs should be kicked
   */
  public boolean isKickExistingPlayers() {
    return kickExistingPlayers;
  }

  /**
   * Determines whether kick-existing-players should only fire when the new connection comes from
   * the same IP address as the existing session.
   *
   * <p>When {@code true}: a duplicate UUID from the same IP kicks the existing session. A duplicate
   * UUID from a different IP is denied instead, leaving the existing player unaffected.
   *
   * <p>When {@code false}: any duplicate UUID kicks the existing session unconditionally.
   *
   * @return true if the kick is restricted to same-IP connections
   */
  public boolean isKickExistingPlayersCheckIp() {
    return kickExistingPlayersCheckIp;
  }

  public boolean isLogPlayerConnections() {
    return logPlayerConnections;
  }

  /**
   * Returns whether Velocity should log when players disconnect from the proxy.
   *
   * @return true if player disconnections should be logged
   */
  public boolean isLogPlayerDisconnections() {
    return logPlayerDisconnections;
  }

  /**
   * Returns whether Velocity should log connections that fail to authenticate
   * or timeout before login completes.
   *
   * @return true if unauthenticated/failed connections should be logged
   */
  public boolean isLogOfflineConnections() {
    return logOfflineConnections;
  }

  /**
   * Returns whether support for Forge clients and plugin messages is disabled.
   *
   * <p>Disabling this helps reduce compatibility issues or plugin message spam
   * for proxies not supporting Forge negotiation.
   *
   * @return true if Forge support is disabled
   */
  public boolean isDisableForge() {
    return disableForge;
  }

  /**
   * Returns whether clients are required to use Mojang's chat signing
   * mechanism introduced in 1.19+.
   *
   * <p>Enabling this improves security and message authenticity, but may
   * impact compatibility with unsigned chat modifications.
   *
   * @return true if chat signing enforcement is enabled
   */
  public boolean enforceChatSigning() {
    return enforceChatSigning;
  }

  /**
   * Returns whether Velocity should convert MiniMessage-formatted headers/footers
   * into legacy text format for older clients.
   *
   * @return true if header/footer translation is enabled
   */
  public boolean isTranslateHeaderFooter() {
    return translateHeaderFooter;
  }

  /**
   * Returns whether Velocity should log the minimum supported client version
   * to the console during startup.
   *
   * @return true if the minimum version should be logged
   */
  public boolean isLogMinimumVersion() {
    return logMinimumVersion;
  }

  /**
   * Gets the minimum allowed Minecraft version that can connect to the proxy.
   *
   * <p>Clients connecting with a lower version than this will be rejected.
   *
   * @return the minimum supported version string (e.g., {@code "1.7.2"})
   */
  public String getMinimumVersion() {
    return minimumVersion;
  }

  /**
   * Gets the minimum allowed Minecraft version for a specific server.
   *
   * <p>If the server has a specific minimum version configured, that value is returned.
   * Otherwise, the global minimum version is returned.
   *
   * @param serverName the name of the server to check
   * @return the minimum supported version string for the server (e.g., {@code "1.7.2"})
   */
  public String getMinimumVersionForServer(final String serverName) {
    return servers.getServerMinimumVersions().getOrDefault(serverName, minimumVersion);
  }

  /**
   * Gets the maximum allowed Minecraft version that can connect to the proxy.
   *
   * <p>Clients connecting with a higher version than this will be rejected.
   * Returns an empty optional if no maximum version limit is configured (UNBOUNDED).
   *
   * @return the maximum supported version string (e.g., {@code "1.21.10"}), or empty if unbounded
   */
  public Optional<String> getMaximumVersion() {
    return isUnbounded(maximumVersion) ? Optional.empty() : Optional.of(maximumVersion);
  }

  /**
   * Gets the maximum allowed Minecraft version for a specific server.
   *
   * <p>If the server has a specific maximum version configured, that value is returned.
   * Otherwise, the global maximum version is used.
   * Returns an empty optional if the effective maximum version is UNBOUNDED.
   *
   * @param serverName the name of the server to check
   * @return the maximum supported version string for the server, or empty if unbounded
   */
  public Optional<String> getMaximumVersionForServer(final String serverName) {
    final String effective = servers.getServerMaximumVersions().getOrDefault(serverName, maximumVersion);
    return isUnbounded(effective) ? Optional.empty() : Optional.of(effective);
  }

  private static boolean isUnbounded(final String version) {
    return UNBOUNDED.equalsIgnoreCase(version);
  }

  /**
   * Whether a {@code handshake-allowed-hosts} entry can never match a handshake host: it has a
   * ':', a '*' or a '/' and is not an IP address literal. An IPv6 literal (sent without brackets by
   * the client) is a valid entry.
   *
   * @param entry the entry as written in the configuration
   * @return {@code true} if the entry must be warned about
   */
  static boolean neverMatches(final String entry) {
    if (entry.startsWith("[")) {
      return true; // the handshake carries an IPv6 host without its brackets
    }
    if (!(entry.contains(":") || entry.contains("*") || entry.contains("/"))) {
      return false;
    }
    try {
      InetAddress.ofLiteral(entry);
      return false;
    } catch (final IllegalArgumentException notAnAddress) {
      return true;
    }
  }

  /**
   * Gets a list of aliases that invoke the {@code /server} command or its variations.
   *
   * <p>These aliases are registered for convenience (e.g. {@code /queue}, {@code /joinqueue}).
   *
   * @return a list of server command aliases
   */
  public List<String> getServerAliases() {
    return this.servers.getServerAliases();
  }

  private static final class Servers {

    private Map<String, BackendServerConfig> servers = ImmutableMap.of(
        "lobby", new BackendServerConfig("127.0.0.1:30066"),
        "factions", new BackendServerConfig("127.0.0.1:30067", PlayerInfoForwarding.MODERN),
        "minigames", new BackendServerConfig("127.0.0.1:30068", PlayerInfoForwarding.LEGACY)
    );

    private List<String> attemptConnectionOrder = ImmutableList.of("lobby");

    private Map<String, String> serverMinimumVersions = ImmutableMap.of();

    private Map<String, String> serverMaximumVersions = ImmutableMap.of();

    /**
     * The strategy used for choosing a fallback server when {@code attemptConnectionOrder}
     * fails or is bypassed (e.g., in multi-proxy setups).
     *
     * <p>Common values include {@code "FIRST_AVAILABLE"}, {@code "MOST_POPULATED"},
     * or {@code "LEAST_POPULATED"}.
     */
    private DynamicFallbackFilter dynamicFallbackFilter;

    /**
     * A list of aliases that invoke server-related commands.
     *
     * <p>These aliases allow players to use commands like {@code /queue} or {@code /server}
     * interchangeably to access the same routing logic.
     */
    @Expose
    private List<String> serverAliases;

    private Servers() {
    }

    private Servers(final CommentedConfig config) {
      this.serverAliases = List.of("joinqueue", "queue", "server");
      this.dynamicFallbackFilter = DynamicFallbackFilter.FIRST_AVAILABLE;

      if (config != null) {
        Map<String, BackendServerConfig> servers = new HashMap<>();
        Map<String, String> serverMinimumVersions = new HashMap<>();
        Map<String, String> serverMaximumVersions = new HashMap<>();
        for (UnmodifiableConfig.Entry entry : config.entrySet()) {
          if (entry.getKey().equalsIgnoreCase("dynamic-fallbacks-filter")) {
            continue;
          }

          if (entry.getValue() instanceof CommentedConfig c) {
            String address = null;
            PlayerInfoForwarding forwardingMode = null;
            for (UnmodifiableConfig.Entry entry2 : c.entrySet()) {
              if (entry2.getKey().equalsIgnoreCase("address")) {
                address = entry2.getValue();
              }

              if (entry2.getKey().equalsIgnoreCase("forwarding-mode")) {
                String forwardingModeName = entry2.getValue();
                forwardingMode = PlayerInfoForwarding.valueOf(
                    forwardingModeName.toUpperCase(Locale.ROOT));
              }

              if (entry2.getKey().equalsIgnoreCase("minimum-version")) {
                serverMinimumVersions.put(cleanValue(entry.getKey()), entry2.getValue());
              }

              if (entry2.getKey().equalsIgnoreCase("maximum-version")) {
                serverMaximumVersions.put(cleanValue(entry.getKey()), entry2.getValue());
              }
            }

            if (address == null) {
              throw new IllegalArgumentException("Server entry " + entry.getKey() + " is missing address!");
            }

            servers.put(cleanValue(entry.getKey()), new BackendServerConfig(address, forwardingMode));
            // Support for old server config system (forwarding mode will be null)
          } else if (entry.getValue() instanceof String v) {
            servers.put(cleanValue(entry.getKey()), new BackendServerConfig(v));
          } else {
            if (!entry.getKey().equalsIgnoreCase("try")
                && !entry.getKey().equalsIgnoreCase("dynamic-fallbacks-filter")
                && !entry.getKey().equalsIgnoreCase("server-aliases")) {
              throw new IllegalArgumentException(
                  "Server entry " + entry.getKey() + " is not a server!");
            }
          }
        }

        this.servers = ImmutableMap.copyOf(servers);
        this.serverMinimumVersions = ImmutableMap.copyOf(serverMinimumVersions);
        this.serverMaximumVersions = ImmutableMap.copyOf(serverMaximumVersions);
        this.attemptConnectionOrder = config.getOrElse("try", attemptConnectionOrder).stream().toList();
        this.dynamicFallbackFilter = config.getEnumOrElse("dynamic-fallbacks-filter", DynamicFallbackFilter.FIRST_AVAILABLE);
        this.serverAliases = config.getOrElse("server-aliases", List.of("joinqueue", "queue", "server"));
      }
    }

    public List<String> getServerAliases() {
      return serverAliases != null ? serverAliases : List.of("joinqueue", "queue", "server");
    }

    private Map<String, BackendServerConfig> getBackendServers() {
      return servers;
    }

    public void setServers(final Map<String, BackendServerConfig> servers) {
      this.servers = servers;
    }

    public List<String> getAttemptConnectionOrder() {
      return attemptConnectionOrder;
    }

    public DynamicFallbackFilter getDynamicFallbackFilter() {
      return dynamicFallbackFilter;
    }

    public void setAttemptConnectionOrder(final List<String> attemptConnectionOrder) {
      this.attemptConnectionOrder = attemptConnectionOrder;
    }

    public Map<String, String> getServerMinimumVersions() {
      return serverMinimumVersions;
    }

    public void setServerMinimumVersions(final Map<String, String> serverMinimumVersions) {
      this.serverMinimumVersions = serverMinimumVersions;
    }

    public Map<String, String> getServerMaximumVersions() {
      return serverMaximumVersions;
    }

    public void setServerMaximumVersions(final Map<String, String> serverMaximumVersions) {
      this.serverMaximumVersions = serverMaximumVersions;
    }

    /**
     * TOML requires keys to match a regex of {@code [A-Za-z0-9_-]} unless it is wrapped in quotes;
     * however, the TOML parser returns the key with the quotes so we need to clean the value.
     *
     * @param value the value to clean
     * @return the cleaned value
     */
    private String cleanValue(final String value) {
      return value.replace("\"", "");
    }

    @Override
    public String toString() {
      return "Servers{"
          + "servers=" + servers
          + ", attemptConnectionOrder=" + attemptConnectionOrder
          + ", serverMinimumVersions=" + serverMinimumVersions
          + ", serverMaximumVersions=" + serverMaximumVersions
          + '}';
    }
  }

  private static final class CommandAliases {

    /**
     * A map of command aliases defined in the configuration.
     *
     * <p>Each key is a command alias (e.g., "hub", "glist"), and the value is a list of
     * actual commands or targets that the alias resolves to (e.g., ["server lobby"]).</p>
     *
     * <p>This allows multiple alternate command inputs to be mapped to the same base command.</p>
     */
    private final Map<String, List<String>> aliases;

    private CommandAliases(final CommentedConfig config) {
      Map<String, List<String>> parsed = new HashMap<>();
      if (config != null) {
        for (UnmodifiableConfig.Entry entry : config.entrySet()) {
          Object value = entry.getValue();
          if (value instanceof List<?> list) {
            parsed.put(entry.getKey(), list.stream().map(Object::toString).toList());
          } else if (value instanceof String str) {
            parsed.put(entry.getKey(), List.of(str));
          } else {
            LOGGER.warn("Invalid value in [command-aliases] for '{}': {}", entry.getKey(), value);
          }
        }
      }

      this.aliases = ImmutableMap.copyOf(parsed);
    }

    public Map<String, List<String>> getAliases() {
      return aliases;
    }

    @Override
    public String toString() {
      return "CommandAliases{"
          + "aliases=" + aliases
          + '}';
    }
  }

  private static final class ProxyCommandAliases {

    /**
     * A map of proxy command aliases defined in the configuration.
     *
     * <p>Each key is a new command name (e.g., "help"), and the value is a list of
     * commands to execute when this command is invoked (e.g., ["velocity info"]).</p>
     *
     * <p>This allows creating new commands that execute other commands, similar to Bukkit's commands.yml.</p>
     */
    private final Map<String, List<String>> aliases;

    private ProxyCommandAliases(final CommentedConfig config) {
      Map<String, List<String>> parsed = new HashMap<>();
      if (config != null) {
        for (UnmodifiableConfig.Entry entry : config.entrySet()) {
          Object value = entry.getValue();
          if (value instanceof List<?> list) {
            parsed.put(entry.getKey(), list.stream().map(Object::toString).toList());
          } else if (value instanceof String str) {
            parsed.put(entry.getKey(), List.of(str));
          } else {
            LOGGER.warn("Invalid value in [proxy-command-aliases] for '{}': {}", entry.getKey(), value);
          }
        }
      }

      this.aliases = ImmutableMap.copyOf(parsed);
    }

    public Map<String, List<String>> getAliases() {
      return aliases;
    }

    @Override
    public String toString() {
      return "ProxyCommandAliases{"
          + "aliases=" + aliases
          + '}';
    }
  }

  private static final class ForcedHosts {

    private Map<String, List<String>> forcedHosts = ImmutableMap.of();

    private boolean forcedHostAsFallback = true;

    private ForcedHosts() {
    }

    private ForcedHosts(final CommentedConfig config) {
      if (config != null) {
        forcedHostAsFallback = config.get("forced-host-as-fallback");

        Map<String, List<String>> forcedHosts = new HashMap<>();
        for (UnmodifiableConfig.Entry entry : config.entrySet()) {
          String key = entry.getKey().toLowerCase(Locale.ROOT);
          if (key.equals("forced-host-as-fallback")) {
            continue;
          }

          if (entry.getValue() instanceof String) {
            forcedHosts.put(key, ImmutableList.of(entry.getValue()));
          } else if (entry.getValue() instanceof List) {
            forcedHosts.put(key, ImmutableList.copyOf((List<String>) entry.getValue()));
          } else {
            LOGGER.warn("Invalid value of type {} in forced hosts!", entry.getValue().getClass());
          }
        }

        this.forcedHosts = ImmutableMap.copyOf(forcedHosts);
      }
    }

    private ForcedHosts(final Map<String, List<String>> forcedHosts) {
      this.forcedHosts = forcedHosts;
    }

    private Map<String, List<String>> getForcedHosts() {
      return forcedHosts;
    }

    private void setForcedHosts(final Map<String, List<String>> forcedHosts) {
      this.forcedHosts = forcedHosts;
    }

    private boolean isForcedHostAsFallback() {
      return forcedHostAsFallback;
    }

    private void setForcedHostAsFallback(boolean forcedHostAsFallback) {
      this.forcedHostAsFallback = forcedHostAsFallback;
    }

    @Override
    public String toString() {
      return "ForcedHosts{"
          + "forcedHosts=" + forcedHosts
          + '}';
    }
  }

  private static final class Commands {

    /**
     * Whether the /server command is enabled.
     * Allows players to view and connect to available servers.
     */
    @Expose
    private boolean serverCommand = true;

    /**
     * Whether the /alert command is enabled.
     * Allows sending broadcast messages to all players across the proxy.
     */
    @Expose
    private boolean alertCommand = true;

    /**
     * Whether the /alertraw command is enabled.
     * Sends raw JSON-formatted broadcast messages to all players.
     */
    @Expose
    private boolean alertRawCommand = true;

    /**
     * Whether the /find command is enabled.
     * Lets users locate which server a specific player is on.
     */
    @Expose
    private boolean findCommand = true;

    /**
     * Whether the /gkick command is enabled.
     * Allows operators to kick players across the entire network.
     */
    @Expose
    private boolean gkickCommand = true;

    /**
     * Whether the /gip command is enabled.
     * Allows operators to retrieve the IP address of an online player.
     */
    @Expose
    private boolean gipCommand = true;

    /**
     * Whether the /glist command is enabled.
     * Displays a list of all online players across all servers.
     */
    @Expose
    private boolean glistCommand = true;

    /**
     * Whether the /plist command is enabled.
     * Displays a list of players on the current server.
     */
    @Expose
    private boolean plistCommand = true;

    /**
     * Whether the /hub command is enabled.
     * Sends players to the default fallback server, typically the hub/lobby.
     */
    @Expose
    private boolean hubCommand = true;

    /**
     * Whether the /ping command is enabled.
     * Allows players to measure their latency to the proxy.
     */
    @Expose
    private boolean pingCommand = true;

    /**
     * Whether the /send command is enabled.
     * Allows transferring players between backend servers.
     */
    @Expose
    private boolean sendCommand = true;

    /**
     * Whether the usage message for /server should override backend-provided messages.
     */
    @Expose
    private boolean overrideServerCommandUsage = false;

    /**
     * Whether the /transfer command is enabled.
     * Allows players to transfer between proxies in a multi-proxy setup.
     */
    @Expose
    private boolean transferEnabled = true;

    private Commands() {
    }

    private Commands(final CommentedConfig config) {
      if (config != null) {
        this.serverCommand = config.getOrElse("server-enabled", true);
        this.alertCommand = config.getOrElse("alert-enabled", true);
        this.alertRawCommand = config.getOrElse("alertraw-enabled", true);
        this.findCommand = config.getOrElse("find-enabled", true);
        this.gkickCommand = config.getOrElse("gkick-enabled", true);
        this.gipCommand = config.getOrElse("gip-enabled", true);
        this.glistCommand = config.getOrElse("glist-enabled", true);
        this.plistCommand = config.getOrElse("plist-enabled", true);
        this.hubCommand = config.getOrElse("hub-enabled", true);
        this.pingCommand = config.getOrElse("ping-enabled", true);
        this.sendCommand = config.getOrElse("send-enabled", true);
        this.overrideServerCommandUsage = config.getOrElse("override-server-command-usage", false);
        this.transferEnabled = config.getOrElse("transfer-enabled", true);
      }
    }

    public boolean isServerEnabled() {
      return serverCommand;
    }

    public boolean isAlertEnabled() {
      return alertCommand;
    }

    public boolean isAlertRawEnabled() {
      return alertRawCommand;
    }

    public boolean isFindEnabled() {
      return findCommand;
    }

    public boolean isGkickEnabled() {
      return gkickCommand;
    }

    public boolean isGipEnabled() {
      return gipCommand;
    }

    public boolean isGlistEnabled() {
      return glistCommand;
    }

    public boolean isPlistEnabled() {
      return plistCommand;
    }

    public boolean isHubEnabled() {
      return hubCommand;
    }

    public boolean isPingEnabled() {
      return pingCommand;
    }

    public boolean isSendEnabled() {
      return sendCommand;
    }

    public boolean isOverrideServerCommandUsage() {
      return overrideServerCommandUsage;
    }

    public boolean isTransferEnabled() {
      return transferEnabled;
    }

    @Override
    public String toString() {
      return "Commands{"
          + "serverCommand=" + serverCommand
          + ", alertCommand=" + alertCommand
          + ", alertRawCommand=" + alertRawCommand
          + ", findCommand=" + findCommand
          + ", glistCommand=" + glistCommand
          + ", plistCommand=" + plistCommand
          + ", hubCommand=" + hubCommand
          + ", pingCommand=" + pingCommand
          + ", sendCommand=" + sendCommand
          + ", overrideServerCommandUsage=" + overrideServerCommandUsage
          + '}';
    }
  }

  private static final class Advanced {

    @Expose
    private int compressionThreshold = 256;

    @Expose
    private int compressionLevel = -1;

    @Expose
    private int loginRatelimit = 3000;

    @Expose
    private int connectionTimeout = 5000;

    @Expose
    private int readTimeout = 30000;

    @Expose
    private boolean proxyProtocol = false;

    @Expose
    private List<String> proxyProtocolTrustedProxies = TrustedProxies.DEFAULT_ENTRIES;

    private TrustedProxies trustedProxies = TrustedProxies.parse(TrustedProxies.DEFAULT_ENTRIES);

    /** The Geyser listener as {@code host:port}; empty disables it. */
    @Expose
    private String geyserListener = "";

    /** Sources allowed to send a PROXY header to the Geyser listener: loopback only by default. */
    @Expose
    private List<String> geyserListenerTrustedProxies = GeyserListenerAddress.DEFAULT_TRUSTED_PROXIES;

    private TrustedProxies geyserTrustedProxies =
        TrustedProxies.parse(GeyserListenerAddress.DEFAULT_TRUSTED_PROXIES);

    /** What to do with a handshake host outside the allow list: off, observe or enforce. */
    @Expose
    private String handshakeHostFilter = "off";

    /** Public names of the proxy, on top of the forced hosts. */
    @Expose
    private List<String> handshakeAllowedHosts = List.of();

    /** What to do with a client plugin message on a channel outside the allow list. */
    @Expose
    private String pluginChannelFilter = "observe";

    @Expose
    private List<String> pluginChannelAllowed = PluginChannels.DEFAULT_ALLOWED;

    /** What to do with a backend registered at run time outside the allowed networks. */
    @Expose
    private String backendAddressFilter = "observe";

    /** Networks (address or CIDR) a backend registered at run time may live in; empty = any. */
    @Expose
    private List<String> backendAllowedNetworks = List.of();

    /** Attack mode: off, observe or enforce. */
    @Expose
    private String attackMode = "observe";

    /** Distinct networks showing an attack sign within the window that switch the mode on; 0 = never. */
    @Expose
    private int attackTriggerCount = 0;

    @Expose
    private int attackTriggerWindowSeconds = 10;

    /** Seconds the attack mode lasts after its last switch-on. */
    @Expose
    private int attackDurationSeconds = 300;

    /** Handshake deadline while the attack mode tightens; 0 = not tightened. */
    @Expose
    private int attackHandshakeTimeoutMs = 2000;

    /** Deadline to finish the login while the attack mode tightens; 0 = not tightened. */
    @Expose
    private int attackLoginTimeoutMs = 10000;

    /** Connections per source per connection-rate-window-ms while tightened; 0 = the usual limit. */
    @Expose
    private int attackConnectionRateLimit = 10;

    /** While the attack mode tightens, only networks with a recent login may connect. */
    @Expose
    private boolean attackKnownSourcesOnly = false;

    /** The most network prefixes the known-sources set holds. */
    @Expose
    private int attackKnownSourcesMax = 20000;

    /** Hours a network prefix stays known after its last successful login. */
    @Expose
    private int attackKnownSourcesTtlHours = 168;

    /** Where the set is saved, so that a restart during an attack does not lock everyone out. */
    @Expose
    private String attackKnownSourcesFile = "known-sources.txt";

    /** Seconds between two saves of the set (only when it changed). */
    @Expose
    private int attackKnownSourcesSaveSeconds = 300;

    /** Seconds a player must stay connected after the login before its network is recorded. */
    @Expose
    private int attackKnownSourceMinPlaySeconds = 300;

    /** The most networks one account may have recorded within the time to live. */
    @Expose
    private int attackKnownSourceMaxPerAccount = 3;

    /** New connections a source may open per window, pings included; 0 = no limit. */
    @Expose
    private int connectionRateLimit = 0;

    @Expose
    private int connectionRateWindowMs = 10000;

    /** Sources never limited (address or CIDR). */
    @Expose
    private List<String> connectionRateExempt = List.of();

    private TrustedProxies connectionRateExemptNetworks = TrustedProxies.parse(List.of());

    /** Milliseconds a connection may take to send its handshake; 0 = no deadline. */
    @Expose
    private int handshakeTimeoutMs = 0;

    @Expose
    private boolean tcpFastOpen = false;

    @Expose
    private boolean bungeePluginMessageChannel = true;

    @Expose
    private boolean showPingRequests = false;

    @Expose
    private boolean failoverOnUnexpectedServerDisconnect = true;

    @Expose
    private boolean announceProxyCommands = true;

    @Expose
    private boolean logCommandExecutions = false;

    @Expose
    private boolean acceptTransfers = false;

    @Expose
    private boolean enableReusePort = false;

    @Expose
    private int commandRateLimit = 50;

    @Expose
    private boolean forwardCommandsIfRateLimited = true;

    @Expose
    private int kickAfterRateLimitedCommands = 0;

    @Expose
    private int tabCompleteRateLimit = 10;

    @Expose
    private int kickAfterRateLimitedTabCompletes = 0;

    /**
     * Whether to allow illegal characters in player chat messages.
     * May improve compatibility with older or modified clients.
     */
    @Expose
    private boolean allowIllegalCharactersInChat = false;

    /**
     * The display string for the backend brand, typically shown in debug tools.
     */
    @Expose
    private String serverBrand = "{backend-brand} ({proxy-brand})";

    /**
     * Legacy-formatted string of {@link #serverBrand}, generated at runtime.
     */
    @Expose
    private String serverBrandAsString;

    /**
     * The version string shown in the ping response when a backend is unavailable.
     */
    @Expose
    private String fallbackVersionPing = "{proxy-brand} {protocol-min}-{protocol-max}";

    /**
     * Legacy-formatted version of {@link #fallbackVersionPing}, generated at runtime.
     */
    @Expose
    private String fallbackVersionPingAsString;

    /**
     * Whether to always display the fallback version in ping, even if backends respond normally.
     */
    @Expose
    private boolean alwaysFallBackPing = true;

    /**
     * Custom brand name shown for the proxy in debug/version displays.
     */
    @Expose
    private String proxyBrandCustom = "BTC Proxy Core";

    /**
     * Custom brand name shown for the backend server in debug/version displays.
     */
    @Expose
    private String backendBrandCustom = "Paper";

    /**
     * Seconds a status ping response is kept per protocol version and virtual host; 0 or -1 = off.
     */
    @Expose
    private double statusCacheTtl = 0;

    /** Failed connections to a backend within the window that make routing avoid it; 0 = off. */
    @Expose
    private int backendCircuitFailures = BackendCircuitBreaker.DEFAULT_FAILURES;

    /** Seconds in which those failed connections are counted. */
    @Expose
    private int backendCircuitWindowSeconds = BackendCircuitBreaker.DEFAULT_WINDOW_SECONDS;

    /** Seconds routing avoids a backend before trying it again. */
    @Expose
    private int backendCircuitOpenSeconds = BackendCircuitBreaker.DEFAULT_OPEN_SECONDS;

    private Advanced() {
    }

    /** A scalar written instead of an array is read as a one-entry list; validate() judges it. */
    private static List<String> entriesOf(final Object value, final List<String> defaults) {
      return switch (value) {
        case null -> defaults;
        case List<?> list -> list.stream().map(String::valueOf).toList();
        default -> List.of(String.valueOf(value));
      };
    }

    private Advanced(final CommentedConfig config) {
      if (config != null) {
        this.compressionThreshold = config.getIntOrElse("compression-threshold", 256);
        this.compressionLevel = config.getIntOrElse("compression-level", -1);
        this.loginRatelimit = config.getIntOrElse("login-ratelimit", 3000);
        this.connectionTimeout = config.getIntOrElse("connection-timeout", 5000);
        this.readTimeout = config.getIntOrElse("read-timeout", 30000);
        if (config.contains("haproxy-protocol")) {
          this.proxyProtocol = config.getOrElse("haproxy-protocol", false);
        } else {
          this.proxyProtocol = config.getOrElse("proxy-protocol", false);
        }
        // A scalar written instead of an array is read as a one-entry list; validate() judges it.
        this.proxyProtocolTrustedProxies = entriesOf(config.get("haproxy-protocol-trusted-proxies"),
            TrustedProxies.DEFAULT_ENTRIES);
        this.trustedProxies = TrustedProxies.parse(this.proxyProtocolTrustedProxies);
        this.geyserListenerTrustedProxies = entriesOf(config.get("geyser-listener-trusted-proxies"),
            GeyserListenerAddress.DEFAULT_TRUSTED_PROXIES);
        this.geyserTrustedProxies = TrustedProxies.parse(this.geyserListenerTrustedProxies);
        final Object geyser = config.get("geyser-listener");
        this.geyserListener = geyser == null ? "" : String.valueOf(geyser).trim();
        this.handshakeHostFilter = String.valueOf(config.getOrElse("handshake-host-filter", "off"));
        this.handshakeAllowedHosts = entriesOf(config.get("handshake-allowed-hosts"), List.of());
        this.pluginChannelFilter = String.valueOf(config.getOrElse("plugin-channel-filter", "observe"));
        this.pluginChannelAllowed = entriesOf(config.get("plugin-channel-allowed"),
            PluginChannels.DEFAULT_ALLOWED);
        this.backendAddressFilter =
            String.valueOf(config.getOrElse("backend-address-filter", "observe"));
        this.backendAllowedNetworks = entriesOf(config.get("backend-allowed-networks"), List.of());
        this.attackMode = String.valueOf(config.getOrElse("attack-mode", "observe"));
        this.attackTriggerCount = config.getIntOrElse("attack-trigger-count", 0);
        this.attackTriggerWindowSeconds = config.getIntOrElse("attack-trigger-window-seconds", 10);
        this.attackDurationSeconds = config.getIntOrElse("attack-duration-seconds", 300);
        this.attackHandshakeTimeoutMs = config.getIntOrElse("attack-handshake-timeout-ms", 2000);
        this.attackLoginTimeoutMs = config.getIntOrElse("attack-login-timeout-ms", 10000);
        this.attackConnectionRateLimit = config.getIntOrElse("attack-connection-rate-limit", 10);
        this.attackKnownSourcesOnly = config.getOrElse("attack-known-sources-only", false);
        this.attackKnownSourcesMax = config.getIntOrElse("attack-known-sources-max", 20000);
        this.attackKnownSourcesTtlHours = config.getIntOrElse("attack-known-sources-ttl-hours", 168);
        this.attackKnownSourcesFile =
            String.valueOf(config.getOrElse("attack-known-sources-file", "known-sources.txt"));
        this.attackKnownSourcesSaveSeconds =
            config.getIntOrElse("attack-known-sources-save-seconds", 300);
        this.attackKnownSourceMinPlaySeconds =
            config.getIntOrElse("attack-known-source-min-play-seconds", 300);
        this.attackKnownSourceMaxPerAccount =
            config.getIntOrElse("attack-known-source-max-per-account", 3);
        this.connectionRateLimit = config.getIntOrElse("connection-rate-limit", 0);
        this.connectionRateWindowMs = config.getIntOrElse("connection-rate-window-ms", 10000);
        this.connectionRateExempt = entriesOf(config.get("connection-rate-exempt"), List.of());
        this.connectionRateExemptNetworks = TrustedProxies.parse(this.connectionRateExempt);
        this.handshakeTimeoutMs = config.getIntOrElse("handshake-timeout-ms", 0);
        this.tcpFastOpen = config.getOrElse("tcp-fast-open", false);
        this.bungeePluginMessageChannel = config.getOrElse("bungee-plugin-message-channel", true);
        this.showPingRequests = config.getOrElse("show-ping-requests", false);
        this.failoverOnUnexpectedServerDisconnect = config
            .getOrElse("failover-on-unexpected-server-disconnect", true);
        this.announceProxyCommands = config.getOrElse("announce-proxy-commands", true);
        this.logCommandExecutions = config.getOrElse("log-command-executions", false);
        this.acceptTransfers = config.getOrElse("accepts-transfers", false);
        this.enableReusePort = config.getOrElse("enable-reuse-port", false);
        this.commandRateLimit = config.getIntOrElse("command-rate-limit", 50);
        this.forwardCommandsIfRateLimited = config.getOrElse("forward-commands-if-rate-limited", true);
        this.kickAfterRateLimitedCommands = config.getIntOrElse("kick-after-rate-limited-commands", 0);
        this.tabCompleteRateLimit = config.getIntOrElse("tab-complete-rate-limit", 10);
        this.kickAfterRateLimitedTabCompletes = config.getIntOrElse("kick-after-rate-limited-tab-completes", 0);
        this.allowIllegalCharactersInChat = config.getOrElse("allow-illegal-characters-in-chat", false);
        this.serverBrand = config.getOrElse("server-brand", "{backend-brand} ({proxy-brand})");
        this.fallbackVersionPing = config.getOrElse("fallback-version-ping", "{proxy-brand} {protocol-min}-{protocol-max}");
        this.alwaysFallBackPing = config.getOrElse("always-fallback-ping", false);
        this.proxyBrandCustom = config.getOrElse("custom-brand-proxy", "BTC Proxy Core");
        this.backendBrandCustom = config.getOrElse("custom-brand-backend", "Paper");
        // A whole number in the toml ("status-cache-ttl = 5") is read as an Integer, not a Double.
        this.statusCacheTtl = config.<Number>getOrElse("status-cache-ttl", 0).doubleValue();
        this.backendCircuitFailures = config.getIntOrElse("backend-circuit-failures",
            BackendCircuitBreaker.DEFAULT_FAILURES);
        this.backendCircuitWindowSeconds = config.getIntOrElse("backend-circuit-window-seconds",
            BackendCircuitBreaker.DEFAULT_WINDOW_SECONDS);
        this.backendCircuitOpenSeconds = config.getIntOrElse("backend-circuit-open-seconds",
            BackendCircuitBreaker.DEFAULT_OPEN_SECONDS);
      }

      this.serverBrandAsString = LegacyComponentSerializer.legacySection()
          .serialize(MiniMessage.miniMessage().deserialize(this.serverBrand));
      this.fallbackVersionPingAsString = LegacyComponentSerializer.legacySection()
          .serialize(MiniMessage.miniMessage().deserialize(this.fallbackVersionPing));
    }

    public int getCompressionThreshold() {
      return compressionThreshold;
    }

    public int getCompressionLevel() {
      return compressionLevel;
    }

    public int getLoginRatelimit() {
      return loginRatelimit;
    }

    public int getConnectionTimeout() {
      return connectionTimeout;
    }

    public int getReadTimeout() {
      return readTimeout;
    }

    public boolean isProxyProtocol() {
      return proxyProtocol;
    }

    public void setProxyProtocol(final boolean proxyProtocol) {
      this.proxyProtocol = proxyProtocol;
    }

    public TrustedProxies getTrustedProxies() {
      return trustedProxies;
    }

    public String getGeyserListener() {
      return geyserListener;
    }

    public TrustedProxies getGeyserTrustedProxies() {
      return geyserTrustedProxies;
    }

    public String getHandshakeHostFilter() {
      return handshakeHostFilter;
    }

    public List<String> getHandshakeAllowedHosts() {
      return handshakeAllowedHosts;
    }

    public String getPluginChannelFilter() {
      return pluginChannelFilter;
    }

    public List<String> getPluginChannelAllowed() {
      return pluginChannelAllowed;
    }

    public String getBackendAddressFilter() {
      return backendAddressFilter;
    }

    public List<String> getBackendAllowedNetworks() {
      return backendAllowedNetworks;
    }

    public String getAttackMode() {
      return attackMode;
    }

    public int getAttackTriggerCount() {
      return attackTriggerCount;
    }

    public int getAttackTriggerWindowSeconds() {
      return attackTriggerWindowSeconds;
    }

    public int getAttackDurationSeconds() {
      return attackDurationSeconds;
    }

    public int getAttackHandshakeTimeoutMs() {
      return attackHandshakeTimeoutMs;
    }

    public int getAttackLoginTimeoutMs() {
      return attackLoginTimeoutMs;
    }

    public int getAttackConnectionRateLimit() {
      return attackConnectionRateLimit;
    }

    public boolean isAttackKnownSourcesOnly() {
      return attackKnownSourcesOnly;
    }

    public int getAttackKnownSourcesMax() {
      return attackKnownSourcesMax;
    }

    public int getAttackKnownSourcesTtlHours() {
      return attackKnownSourcesTtlHours;
    }

    public String getAttackKnownSourcesFile() {
      return attackKnownSourcesFile;
    }

    public int getAttackKnownSourcesSaveSeconds() {
      return attackKnownSourcesSaveSeconds;
    }

    public int getAttackKnownSourceMinPlaySeconds() {
      return attackKnownSourceMinPlaySeconds;
    }

    public int getAttackKnownSourceMaxPerAccount() {
      return attackKnownSourceMaxPerAccount;
    }

    public int getConnectionRateLimit() {
      return connectionRateLimit;
    }

    public int getConnectionRateWindowMs() {
      return connectionRateWindowMs;
    }

    public TrustedProxies getConnectionRateExemptNetworks() {
      return connectionRateExemptNetworks;
    }

    public int getHandshakeTimeoutMs() {
      return handshakeTimeoutMs;
    }

    public boolean isTcpFastOpen() {
      return tcpFastOpen;
    }

    public boolean isBungeePluginMessageChannel() {
      return bungeePluginMessageChannel;
    }

    public boolean isShowPingRequests() {
      return showPingRequests;
    }

    public boolean isFailoverOnUnexpectedServerDisconnect() {
      return failoverOnUnexpectedServerDisconnect;
    }

    public boolean isAnnounceProxyCommands() {
      return announceProxyCommands;
    }

    public boolean isLogCommandExecutions() {
      return logCommandExecutions;
    }

    public boolean isAcceptTransfers() {
      return this.acceptTransfers;
    }

    public boolean isEnableReusePort() {
      return enableReusePort;
    }

    public int getCommandRateLimit() {
      return commandRateLimit;
    }

    public boolean isForwardCommandsIfRateLimited() {
      return forwardCommandsIfRateLimited;
    }

    public int getKickAfterRateLimitedCommands() {
      return kickAfterRateLimitedCommands;
    }

    public int getTabCompleteRateLimit() {
      return tabCompleteRateLimit;
    }

    public int getKickAfterRateLimitedTabCompletes() {
      return kickAfterRateLimitedTabCompletes;
    }

    public boolean isAllowIllegalCharactersInChat() {
      return allowIllegalCharactersInChat;
    }

    public String getServerBrand() {
      return this.serverBrandAsString;
    }

    public String getFallbackVersionPing() {
      return this.fallbackVersionPingAsString;
    }

    public boolean getAlwaysFallBackPing() {
      return this.alwaysFallBackPing;
    }

    public String getProxyBrandCustom() {
      return this.proxyBrandCustom;
    }

    public String getBackendBrandCustom() {
      return this.backendBrandCustom;
    }

    public double getStatusCacheTtl() {
      return this.statusCacheTtl;
    }

    @Override
    public String toString() {
      return "Advanced{"
          + "compressionThreshold=" + compressionThreshold
          + ", compressionLevel=" + compressionLevel
          + ", loginRatelimit=" + loginRatelimit
          + ", connectionTimeout=" + connectionTimeout
          + ", readTimeout=" + readTimeout
          + ", proxyProtocol=" + proxyProtocol
          + ", handshakeHostFilter=" + handshakeHostFilter
          + ", attackMode=" + attackMode
          + ", attackTriggerCount=" + attackTriggerCount
          + ", attackTriggerWindowSeconds=" + attackTriggerWindowSeconds
          + ", attackDurationSeconds=" + attackDurationSeconds
          + ", attackHandshakeTimeoutMs=" + attackHandshakeTimeoutMs
          + ", attackLoginTimeoutMs=" + attackLoginTimeoutMs
          + ", attackConnectionRateLimit=" + attackConnectionRateLimit
          + ", attackKnownSourcesOnly=" + attackKnownSourcesOnly
          + ", attackKnownSourcesMax=" + attackKnownSourcesMax
          + ", attackKnownSourcesTtlHours=" + attackKnownSourcesTtlHours
          + ", connectionRateLimit=" + connectionRateLimit
          + ", connectionRateWindowMs=" + connectionRateWindowMs
          + ", handshakeTimeoutMs=" + handshakeTimeoutMs
          + ", tcpFastOpen=" + tcpFastOpen
          + ", bungeePluginMessageChannel=" + bungeePluginMessageChannel
          + ", showPingRequests=" + showPingRequests
          + ", failoverOnUnexpectedServerDisconnect=" + failoverOnUnexpectedServerDisconnect
          + ", announceProxyCommands=" + announceProxyCommands
          + ", logCommandExecutions=" + logCommandExecutions
          + ", acceptTransfers=" + acceptTransfers
          + ", enableReusePort=" + enableReusePort
          + ", commandRateLimit=" + commandRateLimit
          + ", forwardCommandsIfRateLimited=" + forwardCommandsIfRateLimited
          + ", kickAfterRateLimitedCommands=" + kickAfterRateLimitedCommands
          + ", tabCompleteRateLimit=" + tabCompleteRateLimit
          + ", kickAfterRateLimitedTabCompletes=" + kickAfterRateLimitedTabCompletes
          + ", allowIllegalCharactersInChat=" + allowIllegalCharactersInChat
          + ", statusCacheTtl=" + statusCacheTtl
          + ", backendCircuitFailures=" + backendCircuitFailures
          + ", backendCircuitWindowSeconds=" + backendCircuitWindowSeconds
          + ", backendCircuitOpenSeconds=" + backendCircuitOpenSeconds
          + '}';
    }
  }

  private static final class Query {

    @Expose
    private boolean queryEnabled = false;

    @Expose
    private int queryPort = 25565;

    @Expose
    private String queryMap = "Velocity";

    @Expose
    private boolean showPlugins = false;

    private Query() {
    }

    private Query(final boolean queryEnabled, final int queryPort, final String queryMap, final boolean showPlugins) {
      this.queryEnabled = queryEnabled;
      this.queryPort = queryPort;
      this.queryMap = queryMap;
      this.showPlugins = showPlugins;
    }

    private Query(final CommentedConfig config) {
      if (config != null) {
        this.queryEnabled = config.getOrElse("enabled", false);
        this.queryPort = config.getIntOrElse("port", 25565);
        this.queryMap = config.getOrElse("map", "Velocity");
        this.showPlugins = config.getOrElse("show-plugins", false);
      }
    }

    public boolean isQueryEnabled() {
      return queryEnabled;
    }

    public int getQueryPort() {
      return queryPort;
    }

    public String getQueryMap() {
      return queryMap;
    }

    public boolean shouldQueryShowPlugins() {
      return showPlugins;
    }

    @Override
    public String toString() {
      return "Query{"
          + "queryEnabled=" + queryEnabled
          + ", queryPort=" + queryPort
          + ", queryMap='" + queryMap + '\''
          + ", showPlugins=" + showPlugins
          + '}';
    }
  }

  /**
   * Configuration for metrics.
   */
  public static final class Metrics {

    private boolean enabled = true;

    private Metrics(final CommentedConfig toml) {
      if (toml != null) {
        this.enabled = toml.getOrElse("enabled", true);
      }
    }

    public boolean isEnabled() {
      return enabled;
    }
  }

  /**
   * Configuration for the event loop watchdog and the local Prometheus listener.
   */
  public static final class Observability {

    static final String DEFAULT_PROMETHEUS_BIND = "127.0.0.1:9225";

    private boolean watchdogEnabled = true;
    private long watchdogThresholdMs = 100;
    private boolean prometheusEnabled = false;
    private String prometheusBind = DEFAULT_PROMETHEUS_BIND;

    Observability(final CommentedConfig config) {
      if (config == null) {
        return;
      }
      this.watchdogEnabled = config.getOrElse("watchdog-enabled", true);
      // A whole number in the toml is read as an Integer: go through Number, never cast to long.
      this.watchdogThresholdMs = config.<Number>getOrElse("watchdog-threshold-ms", 100).longValue();
      this.prometheusEnabled = config.getOrElse("prometheus-enabled", false);
      this.prometheusBind = config.getOrElse("prometheus-bind", DEFAULT_PROMETHEUS_BIND);
    }

    /**
     * Checks the settings. The metrics listener has no authentication, so a bind address that is
     * not loopback is refused even while the listener is disabled.
     *
     * @return {@code true} if the settings are sound
     */
    boolean validate() {
      boolean valid = true;
      try {
        MetricsEndpoint.parseLoopbackBind(prometheusBind);
      } catch (final IllegalArgumentException e) {
        LOGGER.error("Invalid observability.prometheus-bind '{}': {}. The metrics listener has no "
            + "authentication and only accepts a loopback address such as 127.0.0.1:9225.",
            prometheusBind, e.getMessage());
        valid = false;
      }
      if (watchdogEnabled && watchdogThresholdMs < 1) {
        LOGGER.error("Invalid observability.watchdog-threshold-ms {}, expected at least 1",
            watchdogThresholdMs);
        valid = false;
      }
      return valid;
    }

    public boolean isWatchdogEnabled() {
      return watchdogEnabled;
    }

    public long getWatchdogThresholdMs() {
      return watchdogThresholdMs;
    }

    public boolean isPrometheusEnabled() {
      return prometheusEnabled;
    }

    public String getPrometheusBind() {
      return prometheusBind;
    }

    @Override
    public boolean equals(final Object other) {
      return other instanceof Observability o
          && watchdogEnabled == o.watchdogEnabled
          && watchdogThresholdMs == o.watchdogThresholdMs
          && prometheusEnabled == o.prometheusEnabled
          && prometheusBind.equals(o.prometheusBind);
    }

    @Override
    public int hashCode() {
      return java.util.Objects.hash(watchdogEnabled, watchdogThresholdMs, prometheusEnabled,
          prometheusBind);
    }
  }

  /**
   * Configuration for packet limiting.
   *
   * @param interval                the interval in seconds to measure packets over
   * @param pps                     the maximum number of packets per second allowed
   * @param bytes                   the maximum number of bytes per second allowed
   * @param bytesAfterDecompression the maximum number of decompressed bytes per second allowed
   */
  public record PacketLimiterConfig(int interval, int pps, int bytes, int bytesAfterDecompression) {
    public static PacketLimiterConfig DEFAULT = new PacketLimiterConfig(7, -1, -1, 5242880);

    /**
     * returns a PacketLimiterConfig from a config section, or the default if the section is null.
     *
     * @param config the configuration object to parse
     * @return the packet limiter config, or the default if {@code config} is null
     */
    public static PacketLimiterConfig fromConfig(CommentedConfig config) {
      if (config != null) {
        return new PacketLimiterConfig(
            config.getIntOrElse("interval", DEFAULT.interval()),
            config.getIntOrElse("packets-per-second", DEFAULT.pps()),
            config.getIntOrElse("bytes-per-second", DEFAULT.bytes()),
            config.getIntOrElse("decompressed-bytes-per-second", DEFAULT.bytesAfterDecompression())
        );
      } else {
        return DEFAULT;
      }
    }
  }

  /**
   * Redis configuration settings for the Velocity proxy.
   *
   * <p>This class provides the configuration options required to establish a connection
   * to a Redis server.
   * It supports settings for connection details (host, port),
   * authentication, SSL usage, and connection management parameters.
   * These settings
   * enable the Velocity proxy to leverage Redis for features such as data caching,
   * synchronization across multiple instances, and custom proxy functionalities.
   *
   * <p>The {@code Redis} configuration class includes options for:
   * <ul>
   * <li>Basic connection parameters, such as {@code host} and {@code port},
   * which specify the target Redis server.</li>
   * <li>Authentication details, including {@code username} and {@code password},
   * which are optional depending on the server's security configuration.</li>
   * <li>SSL support through {@code useSsl} for secure connections, especially
   * recommended for public or cloud-hosted Redis servers.</li>
   * <li>Health check intervals via {@code pingIntervalMs} and timeout settings
   * for identifying unresponsive Redis connections or proxies.</li>
   * </ul>
   * Example usage might include using Redis to synchronize player data, manage
   * distributed cache, or coordinate proxy configurations in a multi-instance environment.
   */
  public static final class Redis {

    @Expose
    private boolean enabled;

    /**
     * The backend type to use for the cache/pub/sub layer.
     * Supported values: "redis", "valkey", "dragonfly".
     * All three are protocol-compatible with Lettuce.
     */
    @Expose
    private String backend = "redis";

    /**
     * The hostname or IP address of the Redis server to connect to.
     */
    @Expose
    private String host;

    /**
     * The port number to connect to on the Redis server.
     */
    @Expose
    private int port;

    /**
     * The optional username to authenticate with the Redis server.
     * This is only required if the Redis server uses ACLs.
     */
    @Expose
    private @Nullable String username;

    /**
     * The password to authenticate with the Redis server, if required.
     */
    @Expose
    private String password;

    /**
     * Whether to use SSL when connecting to the Redis server.
     */
    @Expose
    private boolean useSsl;

    /**
     * The proxy ID to use when identifying this proxy to Redis.
     * If null, the proxy will operate anonymously.
     */
    @Expose
    private @Nullable String proxyId;

    static final String LOGIN_CHECK_DENY = "deny";
    static final String LOGIN_CHECK_ALLOW = "allow";

    /**
     * What a login gets when Redis does not answer the duplicate-login check in time:
     * {@code deny} (no player is ever on two proxies at once) or {@code allow}.
     */
    @Expose
    private String loginCheckFailure = LOGIN_CHECK_DENY;

    private Redis(final CommentedConfig config) {
      if (config == null) {
        return;
      }

      this.enabled = config.getOrElse("enabled", false);
      this.backend = config.getOrElse("backend", "redis");
      this.host = config.getOrElse("host", "127.0.0.1");
      this.port = config.getOrElse("port", 6379);
      this.username = config.getOrElse("username", "");

      if (this.username.isEmpty()) {
        this.username = null;
      }

      this.password = config.get("password");
      this.useSsl = config.getOrElse("use-ssl", false);
      this.proxyId = config.get("proxy-id");

      if (this.proxyId == null || this.proxyId.isEmpty()) {
        this.proxyId = null;
      }

      this.loginCheckFailure = config.getOrElse("login-check-failure", LOGIN_CHECK_DENY)
          .toLowerCase(Locale.ROOT);
    }

    /**
     * Whether a login goes on when Redis does not answer the duplicate-login check in time.
     *
     * @return {@code true} for {@code login-check-failure = "allow"}
     */
    public boolean isLoginAllowedWhenUnchecked() {
      return LOGIN_CHECK_ALLOW.equals(loginCheckFailure);
    }

    public boolean isEnabled() {
      return enabled;
    }

    /**
     * Gets the backend type for the cache/pub/sub layer.
     *
     * @return the backend type: "redis", "valkey", or "dragonfly"
     */
    public String getBackend() {
      return backend;
    }

    /**
     * Gets the Redis server hostname or IP address.
     *
     * @return the Redis host
     */
    public String getHost() {
      return host;
    }


    /**
     * Gets the Redis server port.
     *
     * @return the Redis port
     */
    public int getPort() {
      return port;
    }

    /**
     * Gets the Redis username for authentication, if configured.
     *
     * @return the Redis username, or {@code null} if not set
     */
    public @Nullable String getUsername() {
      return username;
    }

    /**
     * Gets the Redis password for authentication.
     *
     * @return the Redis password
     */
    public String getPassword() {
      return password;
    }

    /**
     * Returns whether SSL is used for connecting to Redis.
     *
     * @return {@code true} if SSL is used, {@code false} otherwise
     */
    public boolean isUseSsl() {
      return useSsl;
    }

    /**
     * Gets the proxy ID used to uniquely identify this instance in Redis,
     * or {@code null} if not explicitly configured.
     *
     * @return the proxy ID or {@code null}
     */
    public @Nullable String getProxyId() {
      return proxyId;
    }

    @Override
    public String toString() {
      return "Redis{"
          + "enabled=" + enabled
          + ", backend=" + backend
          + ", host=" + host
          + ", port=" + port
          + ", username=" + username
          // password excluded for security
          + ", useSsl=" + useSsl
          + '}';
    }
  }

  /**
   * PostgreSQL configuration data.
   *
   * <p>When enabled, BTC Velocity will use PostgreSQL as a persistent storage
   * backend for player data, proxy state, and cross-server synchronization.
   * This is an alternative to MySQL and provides better performance for
   * write-heavy workloads.</p>
   */
  public static final class Postgres {

    @Expose
    private boolean enabled = false;

    @Expose
    private String host = "127.0.0.1";

    @Expose
    private int port = 5432;

    @Expose
    private String database = "btcvelocity";

    @Expose
    private String username = "btcvelocity";

    @Expose
    private String password = "";

    @Expose
    private boolean useSsl = false;

    @Expose
    private int maxPoolSize = 10;

    @Expose
    private int minIdle = 2;

    @Expose
    private long connectionTimeout = 5000;

    @Expose
    private long idleTimeout = 300000;

    @Expose
    private long maxLifetime = 600000;

    @Expose
    private @Nullable String jdbcUrl = null;

    private Postgres(final CommentedConfig config) {
      if (config == null) {
        return;
      }

      this.enabled = config.getOrElse("enabled", false);
      this.host = config.getOrElse("host", "127.0.0.1");
      this.port = config.getOrElse("port", 5432);
      this.database = config.getOrElse("database", "btcvelocity");
      this.username = config.getOrElse("username", "btcvelocity");
      this.password = config.getOrElse("password", "");
      this.useSsl = config.getOrElse("use-ssl", false);
      this.maxPoolSize = config.getOrElse("max-pool-size", 10);
      this.minIdle = config.getOrElse("min-idle", 2);
      this.connectionTimeout = getLong(config, "connection-timeout", 5000L);
      this.idleTimeout = getLong(config, "idle-timeout", 300000L);
      this.maxLifetime = getLong(config, "max-lifetime", 600000L);
      this.jdbcUrl = config.getOrElse("jdbc-url", null);
    }

    /**
     * Reads a numeric config value as a {@code long}. TOML integers that fit in an {@code int}
     * are decoded as {@link Integer} by the config library, so a plain {@code getOrElse} with a
     * {@code long} default would throw {@link ClassCastException}. This normalizes any
     * {@link Number} to {@code long} and falls back to {@code def} when absent.
     *
     * @param config the config section
     * @param path the value key
     * @param def the default value when absent or not numeric
     * @return the value as a long
     */
    private static long getLong(final CommentedConfig config, final String path, final long def) {
      final Object value = config.get(path);
      return value instanceof Number number ? number.longValue() : def;
    }

    public boolean isEnabled() {
      return enabled;
    }

    public String getHost() {
      return host;
    }

    public int getPort() {
      return port;
    }

    public String getDatabase() {
      return database;
    }

    public String getUsername() {
      return username;
    }

    public String getPassword() {
      return password;
    }

    public boolean isUseSsl() {
      return useSsl;
    }

    public int getMaxPoolSize() {
      return maxPoolSize;
    }

    public int getMinIdle() {
      return minIdle;
    }

    public long getConnectionTimeout() {
      return connectionTimeout;
    }

    public long getIdleTimeout() {
      return idleTimeout;
    }

    public long getMaxLifetime() {
      return maxLifetime;
    }

    public @Nullable String getJdbcUrl() {
      return jdbcUrl;
    }

    @Override
    public String toString() {
      return "Postgres{"
          + "enabled=" + enabled
          + ", host='" + host + '\''
          + ", port=" + port
          + ", database='" + database + '\''
          + ", username='" + username + '\''
          + ", useSsl=" + useSsl
          + ", maxPoolSize=" + maxPoolSize
          + ", minIdle=" + minIdle
          + ", connectionTimeout=" + connectionTimeout
          + ", idleTimeout=" + idleTimeout
          + ", maxLifetime=" + maxLifetime
          + '}';
    }
  }

  /**
   * Queue configuration data.
   */
  public static final class Queue {

    @Expose
    private boolean enabled;

    /**
     * A list of server names that should never use the queue system.
     */
    @Expose
    private List<String> noQueueServers;

    /**
     * If true, players are allowed to be in multiple queues simultaneously.
     */
    @Expose
    private boolean allowMultiQueue;

    /**
     * Delay in seconds before attempting to send the player to the target server.
     */
    @Expose
    private double sendDelay;

    /**
     * Delay in seconds before rechecking the queue position and updating players.
     */
    @Expose
    private double queueDelay;

    /**
     * Delay in seconds between sending queue position messages to players.
     */
    @Expose
    private double messageDelay;

    /**
     * Interval in seconds for pinging backend servers to determine availability.
     */
    @Expose
    private double backendPingInterval;

    /**
     * The maximum number of players to transfer from a single queue per tick.
     */
    @Expose
    private int maxBatchSize;

    /**
     * The maximum number of times the proxy should attempt to send a player before failing.
     */
    @Expose
    private int maxSendRetries;

    /**
     * If true, removes the player from the queue after successfully switching servers.
     */
    @Expose
    private boolean removePlayerOnServerSwitch;

    /**
     * If true, forwards the reason a player was kicked while waiting in queue.
     */
    @Expose
    private boolean forwardKickReason;

    /**
     * If true, allows players to join queues that are currently paused.
     */
    @Expose
    private boolean allowPausedQueueJoining;

    /**
     * If true, enables queue fallback during proxy shutdown to move players back to queue servers.
     */
    @Expose
    private boolean queueOnShutdown;

    /**
     * If true, allows the queue system to override BungeeCord plugin messaging behavior.
     */
    @Expose
    private boolean overrideBungeeMessaging;

    /**
     * Aliases that can be used by players to leave the queue (e.g., /leavequeue).
     */
    @Expose
    private List<String> leaveQueueAliases;

    /**
     * Aliases that allow admin interaction with the queue system (e.g., /queueadmin).
     */
    @Expose
    private List<String> queueAdminAliases;

    /**
     * List of proxy IDs that act as master proxies in a multi-proxy setup.
     */
    private List<String> masterProxyIds;

    /**
     * A list of reasons that will prevent a player from joining the queue.
     */
    private List<String> bannedReason;

    /**
     * A map of key-value server pairs for automatic queuing.
     */
    private Map<String, List<String>> autoQueueServers;

    /**
     * The name of the server players are moved to when they enter any queue.
     * Mutually exclusive with auto-queue-servers.
     */
    private String queueServer;

    /**
     * A list of server queues a player is automatically entered into on their first proxy join.
     */
    private List<String> queueOnJoinServers;

    // A whole number in the toml ("send-delay = 2") is read as an Integer, not a Double.
    private static double seconds(final CommentedConfig config, final String key, final double def) {
      return config.<Number>getOrElse(key, def).doubleValue();
    }

    Queue(final CommentedConfig config) {
      if (config == null) {
        return;
      }

      this.enabled = config.getOrElse("enabled", false);
      this.noQueueServers = config.getOrElse("no-queue-servers", List.of());
      this.allowMultiQueue = config.getOrElse("allow-multi-queue", false);
      this.sendDelay = seconds(config, "send-delay", 1.0);
      this.queueDelay = seconds(config, "queue-delay", 0.0);
      this.messageDelay = seconds(config, "message-delay", 1.0);
      this.backendPingInterval = seconds(config, "backend-ping-interval", 5.0);
      this.maxBatchSize = config.getOrElse("max-batch-size", 5);
      this.maxSendRetries = config.getOrElse("max-send-retries", 10);
      this.removePlayerOnServerSwitch = config.getOrElse("remove-player-on-server-switch", true);
      this.forwardKickReason = config.getOrElse("forward-kick-reason", true);
      this.allowPausedQueueJoining = config.getOrElse("allow-paused-queue-joining", false);
      this.queueOnShutdown = config.getOrElse("queue-on-shutdown", true);
      this.overrideBungeeMessaging = config.getOrElse("override-bungee-messaging", true);
      this.leaveQueueAliases = config.getOrElse("leave-queue-aliases", new ArrayList<>());
      this.queueAdminAliases = config.getOrElse("queue-admin-aliases", new ArrayList<>());
      this.masterProxyIds = config.getOrElse("master-proxy-ids", new ArrayList<>());
      this.bannedReason = config.getOrElse("banned-reason", new ArrayList<>());
      this.queueServer = config.getOrElse("queue-server", "");
      this.queueOnJoinServers = parseQueueOnJoinServers(config.get("queue-on-join"));
      this.autoQueueServers = parseAutoQueueServers(config.get("auto-queue-servers"));

      if (!this.queueServer.isEmpty() && !this.autoQueueServers.isEmpty()) {
        LOGGER.warn("Both 'queue-server' and 'auto-queue-servers' are configured in [queue]. "
            + "These features are mutually exclusive; 'auto-queue-servers' will be ignored.");
      }
    }

    private Map<String, List<String>> parseAutoQueueServers(CommentedConfig config) {
      if (config == null) {
        return ImmutableMap.of();
      }
      Map<String, List<String>> autoQueueServers = new HashMap<>();
      for (UnmodifiableConfig.Entry entry : config.entrySet()) {
        String key = entry.getKey();

        if (entry.getValue() instanceof String) {
          String target = entry.getValue();
          autoQueueServers.put(key, ImmutableList.of(target));
        } else if (entry.getValue() instanceof List) {
          List<String> targets = entry.getValue();
          autoQueueServers.put(key, ImmutableList.copyOf(targets));
        } else {
          LOGGER.warn("Invalid value of type {} in auto queue servers!", entry.getValue().getClass());
        }
      }

      return ImmutableMap.copyOf(autoQueueServers);
    }

    private List<String> parseQueueOnJoinServers(Object raw) {
      if (raw instanceof String s) {
        return s.isEmpty() ? ImmutableList.of() : ImmutableList.of(s);
      } else if (raw instanceof List<?> list) {
        return list.stream()
            .filter(e -> e instanceof String)
            .map(e -> (String) e)
            .filter(s -> !s.isEmpty())
            .collect(ImmutableList.toImmutableList());
      }
      return ImmutableList.of();
    }

    /**
     * Returns whether the queue system is enabled.
     *
     * @return {@code true} if the queue system is enabled, {@code false} otherwise
     */
    public boolean isEnabled() {
      return enabled;
    }

    /**
     * Returns whether players should be re-queued during proxy shutdown.
     *
     * @return {@code true} if queue fallback on shutdown is enabled, {@code false} otherwise
     */
    public boolean isQueueOnShutdown() {
      return queueOnShutdown;
    }

    /**
     * Returns whether players can join queues that are currently paused.
     *
     * @return {@code true} if paused queue joining is allowed, {@code false} otherwise
     */
    public boolean isAllowPausedQueueJoining() {
      return allowPausedQueueJoining;
    }

    /**
     * Gets the list of reasons that prevent a player from joining the queue.
     *
     * @return the list of banned reasons
     */
    public List<String> getBannedReason() {
      return this.bannedReason;
    }

    /**
     * Returns whether kick reasons are forwarded to players in the queue.
     *
     * @return {@code true} if kick reasons are forwarded, {@code false} otherwise
     */
    public boolean isForwardKickReason() {
      return forwardKickReason;
    }

    /**
     * Returns whether a player should be removed from the queue after switching servers.
     *
     * @return {@code true} if the player is removed on server switch, {@code false} otherwise
     */
    public boolean isRemovePlayerOnServerSwitch() {
      return removePlayerOnServerSwitch;
    }

    /**
     * Gets the maximum number of times a player can fail to connect before removal.
     *
     * @return the maximum number of connection retries
     */
    public int getMaxSendRetries() {
      return maxSendRetries;
    }

    /**
     * Gets the delay in seconds between sending position update messages to players in queue.
     *
     * @return the message delay in seconds
     */
    public double getMessageDelay() {
      return messageDelay;
    }

    /**
     * Gets the delay in seconds before attempting to send a player to their destination server.
     *
     * @return the send delay in seconds
     */
    public double getSendDelay() {
      return sendDelay;
    }

    /**
     * Gets the delay in seconds before the queue is processed again.
     *
     * @return the queue delay in seconds
     */
    public double getQueueDelay() {
      return this.queueDelay;
    }

    /**
     * Gets the interval in seconds between backend server pings.
     *
     * @return the backend ping interval in seconds
     */
    public double getBackendPingInterval() {
      return backendPingInterval;
    }

    /**
     * Gets the maximum number of players transferred from a single queue per tick.
     *
     * @return the maximum batch size
     */
    public int getMaxBatchSize() {
      return maxBatchSize;
    }

    /**
     * Returns whether players are allowed to join multiple queues simultaneously.
     *
     * @return {@code true} if multi-queue is enabled, {@code false} otherwise
     */
    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    public boolean isAllowMultiQueue() {
      return allowMultiQueue;
    }

    /**
     * Gets the list of servers that are excluded from the queue system.
     *
     * @return a list of server names
     */
    public List<String> getNoQueueServers() {
      return noQueueServers == null ? Collections.emptyList() : noQueueServers;
    }

    /**
     * Whether a server is excluded from the queue system: listed by name, or an instance
     * {@code <listed>-<digits>} of a listed name (CloudNet names its instances that way).
     *
     * @param serverName the registered server name
     * @return {@code true} if the server never uses the queue
     */
    public boolean isNoQueueServer(final String serverName) {
      return matchesNoQueueServer(getNoQueueServers(), serverName);
    }

    static boolean matchesNoQueueServer(final List<String> configured, final String serverName) {
      for (final String listed : configured) {
        if (listed.equals(serverName)) {
          return true;
        }
        final int length = listed.length();
        // The instance form is case-insensitive on the prefix: tasks are written "lobby", services "Lobby-1".
        if (serverName.length() > length + 1
            && serverName.charAt(length) == '-'
            && serverName.regionMatches(true, 0, listed, 0, length)
            && serverName.substring(length + 1).chars().allMatch(c -> c >= '0' && c <= '9')) {
          return true;
        }
      }
      return false;
    }

    /**
     * Returns whether this proxy should override BungeeCord plugin messaging behavior.
     *
     * @return {@code true} if override is enabled, {@code false} otherwise
     */
    public boolean shouldOverrideBungeeMessaging() {
      return overrideBungeeMessaging;
    }

    /**
     * Gets the list of command aliases that allow players to leave the queue.
     *
     * @return a list of leave queue command aliases
     */
    public List<String> getLeaveQueueAliases() {
      return leaveQueueAliases;
    }

    /**
     * Gets the list of command aliases for administrators managing the queue.
     *
     * @return a list of admin queue command aliases
     */
    public List<String> getQueueAdminAliases() {
      return queueAdminAliases;
    }

    /**
     * Gets the list of master proxy identifiers used in a multi-proxy environment.
     *
     * @return a list of master proxy IDs
     */
    public List<String> getMasterProxyIds() {
      return masterProxyIds;
    }

    /**
     * Gets a map of key-value server name pairs for auto-queueing.
     *
     * @return a map of key-value server name pairs.
     */
    public Map<String, List<String>> getAutoQueueServers() {
      return autoQueueServers;
    }

    /**
     * Gets the name of the server players are moved to when they enter any queue.
     * Empty string means disabled.
     *
     * @return the queue server name, or an empty string if not configured
     */
    public String getQueueServer() {
      return queueServer == null ? "" : queueServer;
    }

    /**
     * Gets the list of server queues a player is automatically entered into on their first proxy join.
     *
     * @return list of server names, or an empty list if not configured
     */
    public List<String> getQueueOnJoinServers() {
      return queueOnJoinServers == null ? ImmutableList.of() : queueOnJoinServers;
    }

    @Override
    public String toString() {
      return "Queue{"
          + "enabled=" + enabled
          + ", allowPausedQueueJoining=" + allowPausedQueueJoining
          + ", forwardKickReason=" + forwardKickReason
          + ", removePlayerOnServerSwitch=" + removePlayerOnServerSwitch
          + ", maxSendRetries=" + maxSendRetries
          + ", messageDelay=" + messageDelay
          + ", backendPingInterval=" + backendPingInterval
          + ", maxBatchSize=" + maxBatchSize
          + ", sendDelay=" + sendDelay
          + ", queueDelay=" + queueDelay
          + ", allowMultiQueue=" + allowMultiQueue
          + ", noQueueServers=" + noQueueServers
          + ", overrideBungeeMessaging=" + overrideBungeeMessaging
          + ", leaveQueueAliases=" + leaveQueueAliases
          + ", autoQueueServers=" + autoQueueServers
          + ", queueServer=" + queueServer
          + ", queueOnJoinServers=" + queueOnJoinServers
          + ", queueAdminAliases=" + queueAdminAliases
          + ", masterProxyIds=" + masterProxyIds
          + ", bannedReason=" + bannedReason
          + '}';
    }
  }

  /**
   * Security configuration for anti-decompression-bomb protection and other network-layer
   * safeguards.
   *
   * <p>This configuration block sets the limits of the {@code DecompressionGuard} that the
   * compression decoder applies before inflating, to protect the proxy from malicious
   * clients or backend servers sending small compressed payloads that expand into enormous
   * uncompressed buffers (decompression bombs).</p>
   */
  public static final class Security {

    /**
     * Whether anti-decompression-bomb protection is enabled. When {@code true}, the
     * compression decoder of every connection gets a {@code DecompressionGuard}.
     */
    @Expose
    private boolean enabled;

    /**
     * The maximum allowed decompressed payload size, in bytes. A decompressed buffer larger
     * than this triggers a violation. Default: 8&nbsp;MiB (8&thinsp;388&thinsp;608).
     */
    @Expose
    private int maxDecompressedSize;

    /**
     * The maximum allowed compression ratio (decompressed&nbsp;:&nbsp;compressed). A ratio
     * exceeding this value triggers a violation. Default: 100 (i.e., 100:1).
     */
    @Expose
    private int maxCompressionRatio;

    /**
     * The number of violations tolerated before the offending connection is closed.
     * Default: 3.
     */
    @Expose
    private int maxViolations;

    /**
     * The decompressed size, in bytes, at or above which the compression-ratio check applies.
     * Packets that decompress to less than this are exempt from the ratio check (but still
     * subject to {@link #maxDecompressedSize}). Default: 2&nbsp;MiB (2&thinsp;097&thinsp;152).
     *
     * <p>A high compression ratio only indicates a bomb when the resulting payload is large;
     * legitimate Minecraft packets (chunk, light, movement) frequently exceed 100:1 while
     * remaining tens of kilobytes, and this floor stops them from being flagged.</p>
     */
    @Expose
    private int ratioCheckMinDecompressedSize;

    /**
     * The default maximum decompressed size (8&nbsp;MiB).
     */
    private static final int DEFAULT_MAX_DECOMPRESSED_SIZE = 8 * 1024 * 1024;

    /**
     * The default maximum compression ratio.
     */
    private static final int DEFAULT_MAX_COMPRESSION_RATIO = 100;

    /**
     * The default maximum number of violations.
     */
    private static final int DEFAULT_MAX_VIOLATIONS = 3;

    /**
     * The default ratio-check floor (2&nbsp;MiB).
     */
    private static final int DEFAULT_RATIO_CHECK_MIN_DECOMPRESSED_SIZE = 2 * 1024 * 1024;

    private Security(final CommentedConfig config) {
      if (config == null) {
        // Apply defaults when the [security] section is absent from the config file.
        this.enabled = true;
        this.maxDecompressedSize = DEFAULT_MAX_DECOMPRESSED_SIZE;
        this.maxCompressionRatio = DEFAULT_MAX_COMPRESSION_RATIO;
        this.maxViolations = DEFAULT_MAX_VIOLATIONS;
        this.ratioCheckMinDecompressedSize = DEFAULT_RATIO_CHECK_MIN_DECOMPRESSED_SIZE;
        return;
      }

      this.enabled = config.getOrElse("enabled", true);
      this.maxDecompressedSize = config.getOrElse("max-decompressed-size", DEFAULT_MAX_DECOMPRESSED_SIZE);
      this.maxCompressionRatio = config.getOrElse("max-compression-ratio", DEFAULT_MAX_COMPRESSION_RATIO);
      this.maxViolations = config.getOrElse("max-violations", DEFAULT_MAX_VIOLATIONS);
      this.ratioCheckMinDecompressedSize = config.getOrElse(
          "ratio-check-min-decompressed-size", DEFAULT_RATIO_CHECK_MIN_DECOMPRESSED_SIZE);
    }

    /**
     * Gets whether anti-decompression-bomb protection is enabled.
     *
     * @return {@code true} if the decompression guard should be given to the compression decoder
     */
    public boolean isEnabled() {
      return enabled;
    }

    /**
     * Gets the maximum allowed decompressed payload size.
     *
     * @return the maximum decompressed size in bytes
     */
    public int getMaxDecompressedSize() {
      return maxDecompressedSize;
    }

    /**
     * Gets the maximum allowed compression ratio.
     *
     * @return the maximum compression ratio (decompressed:compressed)
     */
    public int getMaxCompressionRatio() {
      return maxCompressionRatio;
    }

    /**
     * Gets the maximum number of violations before a connection is closed.
     *
     * @return the maximum violation count
     */
    public int getMaxViolations() {
      return maxViolations;
    }

    /**
     * Gets the decompressed-size floor at or above which the compression-ratio check applies.
     *
     * @return the ratio-check floor, in bytes
     */
    public int getRatioCheckMinDecompressedSize() {
      return ratioCheckMinDecompressedSize;
    }

    @Override
    public String toString() {
      return "Security{"
          + "enabled=" + enabled
          + ", maxDecompressedSize=" + maxDecompressedSize
          + ", maxCompressionRatio=" + maxCompressionRatio
          + ", maxViolations=" + maxViolations
          + ", ratioCheckMinDecompressedSize=" + ratioCheckMinDecompressedSize
          + '}';
    }
  }
}
