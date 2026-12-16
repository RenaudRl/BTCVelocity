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

package com.velocitypowered.proxy;

import com.google.common.base.MoreObjects;
import com.google.common.base.Preconditions;
import com.google.common.collect.ImmutableList;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.btcvelocity.api.connection.ListenerOrigin;
import com.btcvelocity.proxy.bridge.BackendCircuitBreaker;
import com.btcvelocity.proxy.bridge.BackendHealthRegistry;
import com.btcvelocity.proxy.bridge.VelocityBridgeChannel;
import com.btcvelocity.api.connection.ClientChannelHook;
import com.btcvelocity.proxy.network.ClientChannelHooks;
import com.btcvelocity.proxy.network.TrackedListener;
import com.btcvelocity.proxy.cluster.ProxyDrain;
import com.btcvelocity.proxy.cluster.VelocityClusterPlayerService;
import com.btcvelocity.proxy.cluster.VelocityClusterProxyService;
import com.btcvelocity.proxy.cluster.local.LocalClusterPlayerService;
import com.btcvelocity.proxy.cluster.local.LocalClusterProxyService;
import com.btcvelocity.proxy.cluster.redis.RedisClusterPlayerService;
import com.btcvelocity.proxy.cluster.redis.RedisClusterProxyService;
import com.btcvelocity.proxy.command.builtin.AlertCommand;
import com.btcvelocity.proxy.command.builtin.AlertRawCommand;
import com.btcvelocity.proxy.command.builtin.BridgeStatusCommand;
import com.btcvelocity.proxy.command.builtin.FindCommand;
import com.btcvelocity.proxy.command.builtin.GipCommand;
import com.btcvelocity.proxy.command.builtin.GkickCommand;
import com.btcvelocity.proxy.command.builtin.HubCommand;
import com.btcvelocity.proxy.command.builtin.LeaveQueueCommand;
import com.btcvelocity.proxy.command.builtin.PingCommand;
import com.btcvelocity.proxy.command.builtin.PlistCommand;
import com.btcvelocity.proxy.command.builtin.ProxyAliasCommand;
import com.btcvelocity.proxy.command.builtin.QueueAdminCommand;
import com.btcvelocity.proxy.command.builtin.SlashServerCommand;
import com.btcvelocity.proxy.command.builtin.TransferCommand;
import com.btcvelocity.proxy.observability.ObservabilityService;
import com.btcvelocity.proxy.permission.PermissionResolverAdapterFactory;
import com.btcvelocity.proxy.queue.RedisVelocityQueueManager;
import com.btcvelocity.proxy.queue.VelocityQueueManager;
import com.btcvelocity.proxy.redis.VelocityRedis;
import com.btcvelocity.proxy.redis.depot.player.PlayerEntry;
import com.btcvelocity.proxy.security.AdmissionStats;
import com.btcvelocity.proxy.security.AttackMode;
import com.btcvelocity.proxy.security.ConnectionAdmission;
import com.btcvelocity.proxy.security.HandshakeHosts;
import com.btcvelocity.proxy.storage.PostgresConfiguration;
import com.btcvelocity.proxy.storage.PostgresPool;
import com.btcvelocity.proxy.storage.VelocityStorageService;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPreShutdownEvent;
import com.velocitypowered.api.event.proxy.ProxyReloadEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.network.ProtocolState;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.config.BackendServerConfig;
import com.velocitypowered.api.proxy.player.ResourcePackInfo;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.util.Favicon;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.api.util.ProxyVersion;
import com.velocitypowered.api.util.ServerLink;
import com.velocitypowered.proxy.command.VelocityCommandManager;
import com.velocitypowered.proxy.command.builtin.BuiltinCommand;
import com.velocitypowered.proxy.command.builtin.CallbackCommand;
import com.velocitypowered.proxy.command.builtin.GlistCommand;
import com.velocitypowered.proxy.command.builtin.SendCommand;
import com.velocitypowered.proxy.command.builtin.ServerCommand;
import com.velocitypowered.proxy.command.builtin.ShutdownCommand;
import com.velocitypowered.proxy.command.builtin.VelocityCommand;
import com.velocitypowered.proxy.config.DynamicProxyFilterMode;
import com.velocitypowered.proxy.config.ProxyAddress;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.player.resourcepack.VelocityResourcePackInfo;
import com.velocitypowered.proxy.connection.util.ServerListPingHandler;
import com.velocitypowered.proxy.console.VelocityConsole;
import com.velocitypowered.proxy.crypto.EncryptionUtils;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.network.ConnectionManager;
import com.velocitypowered.proxy.plugin.VelocityPluginManager;
import com.velocitypowered.proxy.plugin.loader.VelocityPluginContainer;
import com.velocitypowered.proxy.plugin.loader.VelocityPluginDescription;
import com.velocitypowered.proxy.plugin.virtual.VelocityVirtualPlugin;
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import com.velocitypowered.proxy.protocol.util.FaviconSerializer;
import com.velocitypowered.proxy.protocol.util.GameProfileSerializer;
import com.velocitypowered.proxy.scheduler.VelocityScheduler;
import com.velocitypowered.proxy.server.ServerMap;
import com.velocitypowered.proxy.server.VelocityRegisteredServer;
import com.velocitypowered.proxy.util.AddressUtil;
import com.velocitypowered.proxy.util.VelocityChannelRegistrar;
import com.velocitypowered.proxy.util.ratelimit.Ratelimiter;
import com.velocitypowered.proxy.util.ratelimit.Ratelimiters;
import com.sun.management.HotSpotDiagnosticMXBean;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.papermc.pearl.console.log4j.ConsoleShutdown;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.audience.ForwardingAudience;
import net.kyori.adventure.text.Component;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bstats.MetricsBase;
import org.checkerframework.checker.nullness.qual.EnsuresNonNull;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.jetbrains.annotations.NotNull;

/**
 * Implementation of {@link ProxyServer}.
 */
@SuppressWarnings({"unchecked"})
public class VelocityServer implements ProxyServer, ForwardingAudience {

  public static final String VELOCITY_URL = "https://github.com/RenaudRl/BTCVelocity";

  private static final Logger LOGGER = LogManager.getLogger(VelocityServer.class);

  private static final int PRE_SHUTDOWN_TIMEOUT = Integer.getInteger("velocity.pre-shutdown-timeout", 10);

  private static final long STORAGE_HEARTBEAT_INTERVAL_SECONDS =
      Long.getLong("velocity.storage-heartbeat-interval", 30);

  public static final Gson GENERAL_GSON = new GsonBuilder()
      .registerTypeHierarchyAdapter(Favicon.class, FaviconSerializer.INSTANCE)
      .registerTypeHierarchyAdapter(GameProfile.class, GameProfileSerializer.INSTANCE)
      .create();

  private static final Gson PRE_1_16_PING_SERIALIZER = new GsonBuilder()
      .registerTypeHierarchyAdapter(
          Component.class,
          ProtocolUtils.getJsonChatSerializer(ProtocolVersion.MINECRAFT_1_15_2)
              .serializer().getAdapter(Component.class)
      )
      .registerTypeHierarchyAdapter(Favicon.class, FaviconSerializer.INSTANCE)
      .create();

  private static final Gson PRE_1_20_3_PING_SERIALIZER = new GsonBuilder()
      .registerTypeHierarchyAdapter(
          Component.class,
          ProtocolUtils.getJsonChatSerializer(ProtocolVersion.MINECRAFT_1_20_2)
              .serializer().getAdapter(Component.class)
      )
      .registerTypeHierarchyAdapter(Favicon.class, FaviconSerializer.INSTANCE)
      .create();

  private static final Gson MODERN_PING_SERIALIZER = new GsonBuilder()
      .registerTypeHierarchyAdapter(
          Component.class,
          ProtocolUtils.getJsonChatSerializer(ProtocolVersion.MINECRAFT_1_20_3)
              .serializer().getAdapter(Component.class)
      )
      .registerTypeHierarchyAdapter(Favicon.class, FaviconSerializer.INSTANCE)
      .create();

  private final ConnectionManager cm;

  /** The Geyser listener, with the address it is really bound to (not the one a config names). */
  private final TrackedListener geyserListener;

  private final ProxyOptions options;

  private @MonotonicNonNull VelocityConfiguration configuration;

  private @MonotonicNonNull KeyPair serverKeyPair;

  private final ServerMap servers;

  private final VelocityCommandManager commandManager;

  private final AtomicBoolean shutdownInProgress = new AtomicBoolean(false);

  private boolean shutdown = false;

  /**
   * Whether the shutdown sequence has officially begun.
   */
  private boolean startedShutdown = false;

  private final VelocityPluginManager pluginManager;

  private final Map<UUID, ConnectedPlayer> connectionsByUuid = new ConcurrentHashMap<>();

  private final Map<String, ConnectedPlayer> connectionsByName = new ConcurrentHashMap<>();

  private final Object sessionIdLock = new Object();

  private volatile @Nullable UUID sessionId;

  /**
   * Holds a set of all registered BuiltinCommand instances. Used for unregistering these commands later.
   */
  private final Set<BuiltinCommand> registeredBuiltinCommands = new HashSet<>();

  private final VelocityConsole console;

  private @MonotonicNonNull Ratelimiter<InetAddress> ipAttemptLimiter;

  private final AdmissionStats admissionStats = new AdmissionStats();

  /** Inert until the configuration is read; fed by the counters of {@link #admissionStats}. */
  private final AttackMode attackMode = new AttackMode(System::currentTimeMillis, admissionStats);

  /** Saves the known sources while they change; null when attack-mode is off. */
  private volatile @Nullable ScheduledTask knownSourcesTask;

  /** The file that task saves to, as read at startup (a reload does not move it). */
  private volatile Path knownSourcesFile = Path.of("known-sources.txt");

  private final ClientChannelHooks clientChannelHooks = new ClientChannelHooks();

  private volatile @MonotonicNonNull ConnectionAdmission connectionAdmission;

  private @MonotonicNonNull Ratelimiter<UUID> commandRateLimiter;

  private @MonotonicNonNull Ratelimiter<UUID> tabCompleteRateLimiter;

  private final VelocityEventManager eventManager;

  private final VelocityScheduler scheduler;

  private final VelocityChannelRegistrar channelRegistrar = new VelocityChannelRegistrar();

  private final ServerListPingHandler serverListPingHandler;

  /**
   * The system timestamp (in milliseconds) when the proxy started.
   */
  private final long startTime;

  /**
   * The {@link TranslationRegistryManager} instance that manages (registers and unregisters)
   * Velocity's Adventure translations.
   */
  private final TranslationRegistryManager translationRegistryManager = new TranslationRegistryManager();

  /**
   * Coordinates server queues and handles queue assignment logic.
   */
  private @Nullable VelocityQueueManager queueManager;

  /**
   * Provides access to the Redis integration used for multi-proxy features such
   * as queues, dynamic proxy discovery, and global player tracking.
   */
  private @MonotonicNonNull VelocityRedis redis;

  /**
   * The cluster player service for tracking and querying players across the cluster.
   */
  private @MonotonicNonNull VelocityClusterPlayerService clusterPlayerService;

  /**
   * The cluster proxy service for proxy discovery.
   */
  private @MonotonicNonNull VelocityClusterProxyService clusterProxyService;

  /**
   * Drains this proxy on request: refuses new logins and hands the players over to a peer.
   */
  private @MonotonicNonNull ProxyDrain proxyDrain;

  /**
   * The PostgreSQL connection pool, initialized when PostgreSQL storage
   * is enabled in the configuration.
   */
  private @MonotonicNonNull PostgresPool postgresPool;

  /**
   * The storage service backed by PostgreSQL, initialized when
   * PostgreSQL storage is enabled in the configuration.
   */
  private @MonotonicNonNull VelocityStorageService storageService;

  /**
   * The task periodically recording this proxy's heartbeat into the storage backend,
   * scheduled only when PostgreSQL storage is enabled.
   */
  private @MonotonicNonNull ScheduledTask storageHeartbeatTask;

  /**
   * The {@code btc:bridge} channel service used to exchange messages between the proxy
   * and its backend servers.
   */
  private @MonotonicNonNull VelocityBridgeChannel bridgeChannel;

  /**
   * The event loop watchdog and the local metrics listener, stopped at shutdown.
   */
  private volatile @Nullable ObservabilityService observability;

  /**
   * Registry of the latest {@link com.btcvelocity.api.bridge.BridgeMessage.Health} reports
   * received from each backend via the bridge channel.
   */
  private @MonotonicNonNull BackendHealthRegistry backendHealthRegistry;

  VelocityServer(final ProxyOptions options) {
    pluginManager = new VelocityPluginManager(this);
    eventManager = new VelocityEventManager(pluginManager);
    commandManager = new VelocityCommandManager(eventManager, pluginManager);
    scheduler = new VelocityScheduler(pluginManager);
    console = new VelocityConsole(this);
    cm = new ConnectionManager(this);
    geyserListener = new TrackedListener("geyser",
        address -> cm.bind(address, ListenerOrigin.GEYSER), cm::close);
    servers = new ServerMap(this);
    startTime = System.currentTimeMillis();
    serverListPingHandler = new ServerListPingHandler(this);
    this.options = options;
  }

  public KeyPair getServerKeyPair() {
    return serverKeyPair;
  }

  /**
   * Returns the queue manager, or {@code null} when it was not created at startup.
   *
   * @return the {@link VelocityQueueManager} or {@code null}
   */
  public @Nullable VelocityQueueManager getQueueManagerOrNull() {
    return queueManager;
  }

  /**
   * Returns the queue manager currently in use.
   * Will throw when the queue is not enabled. Please check this beforehand with {@link #isQueueEnabled()}.
   *
   * @return the {@link VelocityQueueManager}, or throws {@link IllegalStateException} if not initialized
   */
  @Override
  public VelocityQueueManager getQueueManager() {
    if (queueManager == null) {
      throw new IllegalStateException("Queue is not enabled.");
    }

    return queueManager;
  }

  /**
   * Returns the {@link VelocityRedis} instance for interacting with Redis features.
   *
   * @return the {@link VelocityRedis} instance
   */
  public VelocityRedis getRedis() {
    return redis;
  }

  /**
   * Returns the {@link PostgresPool} instance, or {@code null} if PostgreSQL
   * storage is not enabled.
   *
   * @return the {@link PostgresPool} instance, or {@code null}
   */
  public @Nullable PostgresPool getPostgresPool() {
    return postgresPool;
  }

  /**
   * Returns the {@link VelocityStorageService} instance, or {@code null} if
   * PostgreSQL storage is not enabled.
   *
   * @return the {@link VelocityStorageService} instance, or {@code null}
   */
  public @Nullable VelocityStorageService getStorageService() {
    return storageService;
  }

  /**
   * Returns the {@link VelocityBridgeChannel} used to exchange {@code btc:bridge} messages
   * with backend servers.
   *
   * @return the bridge channel
   */
  public VelocityBridgeChannel getBridgeChannel() {
    return bridgeChannel;
  }

  /**
   * Reads the known sources saved by the last run, then saves them again while they change. The
   * file I/O runs on the scheduler's threads and at startup/shutdown, never on a Netty event loop.
   */
  private void startKnownSourcesSnapshots() {
    final Path file = Path.of(configuration.getAttackKnownSourcesFile());
    if (attackMode.status().mode() == HandshakeHosts.Mode.OFF) {
      return;
    }
    this.knownSourcesFile = file;
    try {
      LOGGER.info("Loaded {} known source network(s) from {}",
          attackMode.knownSources().load(file), file);
    } catch (final IOException e) {
      LOGGER.warn("Could not read the known sources from {}: starting with none", file, e);
    }
    final int seconds = configuration.getAttackKnownSourcesSaveSeconds();
    knownSourcesTask = scheduler
        .buildTask(VelocityVirtualPlugin.INSTANCE, () -> saveKnownSources(file))
        .delay(seconds, TimeUnit.SECONDS)
        .repeat(seconds, TimeUnit.SECONDS)
        .schedule();
  }

  private void saveKnownSources(final Path file) {
    try {
      attackMode.knownSources().saveIfChanged(file);
    } catch (final IOException e) {
      LOGGER.warn("Could not save the known sources to {}: will try again", file, e);
    }
  }

  /**
   * Schedules the periodic task recording this proxy's heartbeat into the storage backend.
   *
   * <p>The heartbeat lets other proxies and external tooling tell apart a proxy that is
   * up but empty from one that has died, which a player count alone cannot express.</p>
   */
  private void scheduleStorageHeartbeatTask() {
    storageHeartbeatTask = scheduler
        .buildTask(VelocityVirtualPlugin.INSTANCE, this::updateStorageHeartbeat)
        .delay(STORAGE_HEARTBEAT_INTERVAL_SECONDS, TimeUnit.SECONDS)
        .repeat(STORAGE_HEARTBEAT_INTERVAL_SECONDS, TimeUnit.SECONDS)
        .schedule();
  }

  /**
   * Records the current player count and uptime of this proxy into the storage backend.
   */
  private void updateStorageHeartbeat() {
    final long uptimeSeconds = (System.currentTimeMillis() - startTime) / 1000;

    storageService.updateProxyHeartbeat(getProxyId(), getPlayerCount(), uptimeSeconds)
        .exceptionally(ex -> {
          LOGGER.warn("Unable to record the proxy heartbeat", ex);

          return null;
        });
  }

  /**
   * Returns the {@link BackendHealthRegistry} that stores the latest health report from
   * each backend server.
   *
   * @return the backend health registry
   */
  public BackendHealthRegistry getBackendHealthRegistry() {
    return backendHealthRegistry;
  }

  /**
   * Returns the hooks run on every new client channel.
   *
   * @return the client channel hooks
   */
  public ClientChannelHooks getClientChannelHooks() {
    return clientChannelHooks;
  }

  @Override
  public void addClientChannelHook(final Object plugin, final ClientChannelHook hook) {
    clientChannelHooks.add(pluginId(plugin), hook);
  }

  @Override
  public void removeClientChannelHook(final Object plugin, final ClientChannelHook hook) {
    clientChannelHooks.remove(pluginId(plugin), hook);
  }

  // the same check as the event manager: only a loaded plugin instance may own a hook
  private String pluginId(final Object plugin) {
    return pluginManager.ensurePluginContainer(Objects.requireNonNull(plugin, "plugin"))
        .getDescription().getId();
  }

  @Override
  public boolean isBackendAvoided(final String serverName) {
    return backendHealthRegistry != null && backendHealthRegistry.isAvoided(serverName);
  }

  @Override
  public boolean isBackendHalfOpen(final String serverName) {
    return backendHealthRegistry != null
        && backendHealthRegistry.circuitState(serverName) == BackendCircuitBreaker.State.HALF_OPEN;
  }

  @Override
  public final VelocityConfiguration getConfiguration() {
    return this.configuration;
  }

  /**
   * Gets the system timestamp (in milliseconds) when the proxy started.
   *
   * @return the proxy startup time
   */
  public long getStartTime() {
    return startTime;
  }

  @Override
  public ProxyVersion getVersion() {
    Package pkg = VelocityServer.class.getPackage();
    String implName;
    String implVersion;
    String implVendor;
    if (pkg != null) {
      implName = MoreObjects.firstNonNull(pkg.getImplementationTitle(), "BTC Proxy Core");
      implVersion = MoreObjects.firstNonNull(pkg.getImplementationVersion(), "1.0.0-BTC");
      implVendor = MoreObjects.firstNonNull(pkg.getImplementationVendor(), "BTC-Velocity-Expert");
    } else {
      implName = "BTC Proxy Core";
      implVersion = "1.0.0-BTC";
      implVendor = "BTC-Velocity-Expert";
    }

    return new ProxyVersion(implName, implVendor, implVersion);
  }

  /**
   * Indicates whether the shutdown sequence has begun.
   *
   * @return {@code true} if shutdown has started, otherwise {@code false}
   */
  public boolean isStartedShutdown() {
    return this.startedShutdown;
  }

  private VelocityPluginContainer createVirtualPlugin() {
    ProxyVersion version = getVersion();
    PluginDescription description = new VelocityPluginDescription(
        "btc-proxy-core", version.getName(), version.getVersion(), "The high-performance BTC Proxy Core",
            version.getName().equals("BTC Proxy Core") ? VELOCITY_URL : null,
            ImmutableList.of(version.getVendor()), Collections.emptyList(),
            Collections.emptyList(), null);
    VelocityPluginContainer container = new VelocityPluginContainer(description);
    container.setInstance(VelocityVirtualPlugin.INSTANCE);
    return container;
  }

  @Override
  public VelocityCommandManager getCommandManager() {
    return commandManager;
  }

  void awaitProxyShutdown() {
    cm.getBossGroup().terminationFuture().syncUninterruptibly();
  }

  /**
   * Starts the Velocity proxy, initializing all required systems including networking,
   * plugin management, configuration loading, and event dispatching.
   *
   * <p>This method should be called exactly once during proxy bootstrap. It prepares the proxy
   * to begin accepting player connections and enables plugin interactions.</p>
   *
   * <p>This method ensures that all critical fields (such as {@code serverKeyPair}, {@code scheduler},
   * {@code cm}, and {@code configuration}) are initialized before completing.</p>
   *
   * @throws RuntimeException if startup configuration is invalid or plugin loading fails
   */
  @EnsuresNonNull({"serverKeyPair", "servers", "pluginManager", "eventManager", "scheduler",
      "console", "cm", "configuration"})
  void start() {
    LOGGER.info("Booting up {} {}...", getVersion().getName(), getVersion().getVersion());
    console.setupStreams();
    pluginManager.registerPlugin(this.createVirtualPlugin());

    // Yes, you're reading that correctly. We're generating a 1024-bit RSA keypair. Sounds
    // dangerous, right? We're well within the realm of factoring such a key...
    //
    // You can blame Mojang. For the record, we also don't consider the Minecraft protocol
    // encryption scheme to be secure, and it has reached the point where any serious cryptographic
    // protocol needs a refresh. There are multiple obvious weaknesses, and this is far from the
    // most serious.
    //
    // If you are using Minecraft in a security-sensitive application, *I don't know what to say.*
    serverKeyPair = EncryptionUtils.createRsaKeyPair(1024);

    cm.logChannelInformation();

    // Check for JVM optimizations (Java 25+)
    if (!System.getProperty("java.vm.name").contains("OpenJDK") || !System.getProperty("java.version").startsWith("25")) {
      LOGGER.warn("BTC Proxy Core is optimized for Java 25. Current environment: {}", System.getProperty("java.version"));
    }

    // Check for Generational ZGC
    if (!isVmOptionEnabled("UseZGC")) {
      LOGGER.warn("Generational ZGC is NOT enabled. Performance may be degraded. Add -XX:+UseZGC to your startup flags.");
    }

    // Check for Compact Object Headers (JEP 519)
    if (!isVmOptionEnabled("UseCompactObjectHeaders")) {
      LOGGER.info("Compact Object Headers (JEP 519) are not active. For maximum RAM density, add -XX:+UseCompactObjectHeaders.");
    }

    this.doStartupConfigLoad();

    if (getConfiguration().getRedis().getProxyId() == null && getConfiguration().getRedis().isEnabled()) {
      throw new IllegalArgumentException("'proxy-id' cannot be null when redis is enabled!");
    }

    if ((getConfiguration().getQueue().getMasterProxyIds() == null
        || getConfiguration().getQueue().getMasterProxyIds().isEmpty()) && getConfiguration().getQueue().isEnabled()) {
      throw new IllegalArgumentException("'master-proxy-ids' cannot be empty when queues is enabled!");
    }

    for (ServerInfo cliServer : options.getServers()) {
      servers.register(cliServer);
    }

    if (!options.isIgnoreConfigServers()) {
      for (Map.Entry<String, BackendServerConfig> entry : configuration.getBackendServers().entrySet()) {
        servers.register(new ServerInfo(entry.getKey(), AddressUtil.parseAddress(entry.getValue().address()), entry.getValue().forwardingMode()));
      }
    }

    if (configuration.getRedis().isEnabled()) {
      redis = new VelocityRedis(this);

      clusterPlayerService = new RedisClusterPlayerService(this, redis);
      clusterProxyService = new RedisClusterProxyService(redis);

      if (configuration.getQueue().isEnabled()) {
        queueManager = new RedisVelocityQueueManager(this);
      }
    } else {
      clusterPlayerService = new LocalClusterPlayerService(this);
      clusterProxyService = new LocalClusterProxyService(this);

      if (configuration.getQueue().isEnabled()) {
        queueManager = new VelocityQueueManager(this);
      }
    }
    proxyDrain = createProxyDrain();

    // Initialize PostgreSQL storage if enabled
    if (configuration.getPostgres() != null && configuration.getPostgres().isEnabled()) {
      final VelocityConfiguration.Postgres pgConfig = configuration.getPostgres();
      final PostgresConfiguration poolConfig = PostgresConfiguration.builder()
          .host(pgConfig.getHost())
          .port(pgConfig.getPort())
          .database(pgConfig.getDatabase())
          .username(pgConfig.getUsername())
          .password(pgConfig.getPassword())
          .useSsl(pgConfig.isUseSsl())
          .maxPoolSize(pgConfig.getMaxPoolSize())
          .minIdle(pgConfig.getMinIdle())
          .connectionTimeout(pgConfig.getConnectionTimeout())
          .idleTimeout(pgConfig.getIdleTimeout())
          .maxLifetime(pgConfig.getMaxLifetime())
          .jdbcUrl(pgConfig.getJdbcUrl())
          .build();

      postgresPool = new PostgresPool(poolConfig);
      try {
        postgresPool.initializeSchema();
      } catch (SQLException e) {
        throw new RuntimeException("Failed to initialize PostgreSQL schema", e);
      }
      storageService = new VelocityStorageService(postgresPool, this);
      scheduleStorageHeartbeatTask();
      LOGGER.info("PostgreSQL storage backend enabled and initialized");
    }

    // Initialize the btc:bridge channel for proxy <-> backend messaging
    bridgeChannel = new VelocityBridgeChannel(this);
    backendHealthRegistry = new BackendHealthRegistry(BackendHealthRegistry.DEFAULT_FRESHNESS_MILLIS,
        System::currentTimeMillis, new BackendCircuitBreaker(
            configuration.getBackendCircuitFailures(),
            configuration.getBackendCircuitWindowSeconds() * 1_000L,
            configuration.getBackendCircuitOpenSeconds() * 1_000L,
            System::currentTimeMillis));
    bridgeChannel.registerListener(backendHealthRegistry::onHealth);
    // Proxy-driven social transport (connect / party warp) from the social extensions.
    bridgeChannel.registerListener(
        new com.btcvelocity.proxy.bridge.SocialTransferHandler(clusterPlayerService, this));

    registerCommands();

    LOGGER.info("Loading localizations...");
    translationRegistryManager.registerTranslations();

    ipAttemptLimiter = Ratelimiters.createWithMilliseconds(configuration.getLoginRatelimit());
    attackMode.configure(configuration.getAttackModeSettings());
    admissionStats.onRecord(attackMode::onEvent);
    startKnownSourcesSnapshots();
    connectionAdmission = configuration.createConnectionAdmission(admissionStats, attackMode);
    commandRateLimiter = Ratelimiters.createWithMilliseconds(configuration.getCommandRatelimit());
    tabCompleteRateLimiter = Ratelimiters.createWithMilliseconds(configuration.getTabCompleteRatelimit());
    loadPlugins();

    // Go ahead and fire the proxy initialization event. We block since plugins should have a chance
    // to fully initialize before we accept any connections to the server.
    eventManager.fire(new ProxyInitializeEvent()).join();

    // init console permissions after plugins are loaded
    console.setupPermissions();

    // The Geyser listener first: if it cannot be bound the proxy fails to start, instead of
    // running half-way with players able to join but not Geyser.
    this.geyserListener.start(configuration.getGeyserListener());

    final Integer port = this.options.getPort();
    if (port != null) {
      LOGGER.debug("Overriding bind port to {} from command line option", port);
      this.cm.bind(new InetSocketAddress(configuration.getBind().getHostString(), port));
    } else {
      this.cm.bind(configuration.getBind());
    }

    final Boolean haproxy = this.options.isHaproxy();
    if (haproxy != null) {
      LOGGER.debug("Overriding HAProxy protocol to {} from command line option", haproxy);
      configuration.setProxyProtocol(haproxy);
    }

    if (configuration.isQueryEnabled()) {
      this.cm.queryBind(configuration.getBind().getHostString(), configuration.getQueryPort());
    }

    this.observability = ObservabilityService.start(this, cm.getWorkerGroup(),
        configuration.getObservability());

    final String defaultPackage = new String(new byte[] {'o', 'r', 'g', '.', 'b', 's', 't', 'a', 't', 's' });
    if (!MetricsBase.class.getPackage().getName().startsWith(defaultPackage)) {
      Metrics.VelocityMetrics.startMetrics(this, configuration.getMetrics());
    } else {
      LOGGER.warn("debug environment, metrics is disabled!");
    }
  }

  /**
   * Returns whether a HotSpot VM option is actually in effect.
   *
   * <p>This queries the VM for the option's effective value rather than scanning the command line.
   * A flag can be active without appearing in the arguments (ergonomics, {@code JAVA_TOOL_OPTIONS}),
   * and conversely the arguments say nothing about whether the VM honoured it.</p>
   *
   * @param option the option name, without the {@code -XX:} prefix
   * @return true if the option exists on this VM and is enabled
   */
  private static boolean isVmOptionEnabled(final String option) {
    try {
      final HotSpotDiagnosticMXBean bean =
          ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
      return bean != null && "true".equals(bean.getVMOption(option).getValue());
    } catch (final IllegalArgumentException | UnsupportedOperationException e) {
      // Option unknown to this VM, or not a HotSpot VM at all.
      return false;
    }
  }

  @SuppressFBWarnings("DM_EXIT")
  private void doStartupConfigLoad() {
    try {
      Path configPath = Path.of("velocity.toml");
      configuration = VelocityConfiguration.read(configPath);

      if (!configuration.validate()) {
        LOGGER.error("Your configuration is invalid. Velocity will not start up until the errors "
            + "are resolved.");
        ConsoleShutdown.shutdown();
        System.exit(1);
      }

      commandManager.setAnnounceProxyCommands(configuration.isAnnounceProxyCommands());
    } catch (Exception e) {
      LOGGER.error("Unable to read/load/save your velocity.toml. The server will shut down.", e);
      ConsoleShutdown.shutdown();
      System.exit(1);
    }
  }

  private void loadPlugins() {
    LOGGER.info("Loading plugins...");

    try {
      Path pluginPath = Path.of("plugins");
      ArrayList<Path> additionalPlugins = new ArrayList<>();

      if (!pluginPath.toFile().exists()) {
        Files.createDirectory(pluginPath);
      } else {
        if (!pluginPath.toFile().isDirectory()) {
          LOGGER.warn("Plugin location {} is not a directory, continuing without loading plugins",
              pluginPath);
          return;
        }
      }

      for (String additionalPluginPath : options.getAdditionalPlugins()) {
        Path path = Path.of(additionalPluginPath);
        if (!Files.exists(path)) {
          LOGGER.warn("Unable to find plugin file by path {}", additionalPluginPath);
          continue;
        }

        if (!path.toFile().isFile()) {
          LOGGER.warn("Plugin {} is not a file", additionalPluginPath);
          continue;
        }

        additionalPlugins.add(path);
      }

      pluginManager.loadPlugins(pluginPath, additionalPlugins);
    } catch (Exception e) {
      LOGGER.error("Couldn't load plugins", e);
    }

    // Register the plugin main classes so that we can fire the proxy initialize event
    for (PluginContainer plugin : pluginManager.getPlugins()) {
      Optional<?> instance = plugin.getInstance();
      if (instance.isPresent()) {
        try {
          eventManager.registerInternally(plugin, instance.get());
        } catch (Exception e) {
          LOGGER.error("Unable to register plugin listener for {}",
              plugin.getDescription().getName().orElse(plugin.getDescription().getId()), e);
        }
      }
    }

    LOGGER.info("Loaded {} plugins", pluginManager.getPlugins().size());
  }

  public Bootstrap createBootstrap(final @Nullable EventLoopGroup group) {
    return this.cm.createWorker(group);
  }

  public ChannelInitializer<Channel> getBackendChannelInitializer() {
    return this.cm.backendChannelInitializer.get();
  }

  public ServerListPingHandler getServerListPingHandler() {
    return serverListPingHandler;
  }

  public boolean isShutdown() {
    return shutdown;
  }

  /**
   * Reloads the proxy's configuration.
   *
   * @return {@code true} if successful, {@code false} if we can't read the configuration
   * @throws IOException if we can't read {@code velocity.toml}
   */
  public boolean reloadConfiguration() throws IOException {
    Path configPath = Path.of("velocity.toml");
    VelocityConfiguration newConfiguration = VelocityConfiguration.read(configPath);

    if (!newConfiguration.validate()) {
      return false;
    }

    unregisterCommands();

    final VelocityConfiguration oldConfiguration = this.configuration;
    this.configuration = newConfiguration;
    serverListPingHandler.getStatusCache().clear();
    if (!oldConfiguration.getObservability().equals(newConfiguration.getObservability())) {
      LOGGER.warn("[observability] changed: restart the proxy to apply");
    }

    // Only servers from velocity.toml are touched: those registered through the API stay.
    // Players of removed or replaced servers are moved to a fallback server below.
    Collection<ConnectedPlayer> evacuate = servers.applyConfiguredServers(
        oldConfiguration.getBackendServers(), newConfiguration.getBackendServers());

    registerCommands();

    translationRegistryManager.unregisterTranslations();

    translationRegistryManager.registerTranslations();

    // If we had any players to evacuate, let's move them now. Wait until they are all moved off.
    if (!evacuate.isEmpty()) {
      CountDownLatch latch = new CountDownLatch(evacuate.size());
      for (ConnectedPlayer player : evacuate) {
        Optional<VelocityRegisteredServer> next = player.currentServerRetrySession().getNextServerToTry();
        if (next.isPresent()) {
          player.createConnectionRequest(next.get()).connectWithIndication()
              .whenComplete((success, ex) -> {
                if (ex != null || success == null || !success) {
                  player.disconnect(Component.text("Your server has been changed, but we could "
                      + "not move you to any fallback servers."));
                }
                latch.countDown();
              });
        } else {
          latch.countDown();
          player.disconnect(Component.text("Your server has been changed, but we could "
              + "not move you to any fallback servers."));
        }
      }
      try {
        latch.await();
      } catch (InterruptedException e) {
        LOGGER.error("Interrupted whilst moving players", e);
        Thread.currentThread().interrupt();
      }
    }

    // If we have a new bind address, bind to it
    if (!configuration.getBind().equals(newConfiguration.getBind())) {
      this.cm.bind(newConfiguration.getBind());
      this.cm.close(configuration.getBind());
    }

    // The Geyser listener, after the main one so that an address can move from one to the other.
    // It compares with the address it is bound to: this.configuration is already the new one.
    this.geyserListener.reload(newConfiguration.getGeyserListener());

    boolean queryPortChanged = newConfiguration.getQueryPort() != configuration.getQueryPort();
    boolean queryAlreadyEnabled = configuration.isQueryEnabled();
    boolean queryEnabled = newConfiguration.isQueryEnabled();
    if (queryAlreadyEnabled && (!queryEnabled || queryPortChanged)) {
      this.cm.close(new InetSocketAddress(
          configuration.getBind().getHostString(), configuration.getQueryPort()));
    }
    if (queryEnabled && (!queryAlreadyEnabled || queryPortChanged)) {
      this.cm.queryBind(newConfiguration.getBind().getHostString(),
          newConfiguration.getQueryPort());
    }

    commandManager.setAnnounceProxyCommands(newConfiguration.isAnnounceProxyCommands());
    ipAttemptLimiter = Ratelimiters.createWithMilliseconds(newConfiguration.getLoginRatelimit());
    attackMode.configure(newConfiguration.getAttackModeSettings());
    connectionAdmission = newConfiguration.createConnectionAdmission(admissionStats, attackMode);
    this.configuration = newConfiguration;
    eventManager.fireAndForget(new ProxyReloadEvent());

    if (queueManager != null) {
      queueManager.reload();
    }

    if (!this.getConfiguration().getServerLinks().isEmpty()) {
      for (ConnectedPlayer player : this.getAllPlayers()) {
        if (player.getProtocolVersion().noLessThan(ProtocolVersion.MINECRAFT_1_21)) {
          try {
            if (player.getProtocolState() == ProtocolState.CONFIGURATION || player.getProtocolState() == ProtocolState.PLAY) {
              String serverName = player.getCurrentServer().map(s -> s.getServerInfo().getName()).orElse("");
              List<ServerLink> scopedLinks = getConfiguration().getServerLinksFor(serverName);
              player.setServerLinks(scopedLinks);
            }
          } catch (IllegalStateException ignored) {
            // Ignore illegal state to ensure each viable reload is successful.
          }
        }
      }
    }

    return true;
  }

  private void unregisterCommands() {
    for (BuiltinCommand command : registeredBuiltinCommands) {
      unregisterCommand(command.label());
    }
    registeredBuiltinCommands.clear();

    for (String alias : configuration.getProxyCommandAliases().keySet()) {
      unregisterCommand(alias);
    }
  }

  private void unregisterCommand(final String command) {
    CommandMeta meta = commandManager.getCommandMeta(command);
    if (meta != null) {
      if (meta.getPlugin() == VelocityVirtualPlugin.INSTANCE) {
        commandManager.unregister(meta);
      } else {
        LOGGER.debug("Could not unregister command /{}, command not registered by Velocity.", command);
      }
    }
  }

  private void registerCommands() {
    registerCommand(VelocityCommand::new);
    registerCommand(CallbackCommand::new);
    registerCommand(ShutdownCommand::new);
    registerCommand(BridgeStatusCommand::new);
    registerCommand(configuration.isAlertEnabled(), AlertCommand::new);
    registerCommand(configuration.isAlertRawEnabled(), AlertRawCommand::new);
    registerCommand(configuration.isFindEnabled(), FindCommand::new);
    registerCommand(configuration.isGkickEnabled(), GkickCommand::new);
    registerCommand(configuration.isGipEnabled(), GipCommand::new);
    registerCommand(configuration.isTransferEnabled(), TransferCommand::new);
    // In multi-proxy mode, /plist is a superset of /glist (adds proxy filtering).
    // Avoid registering both simultaneously to prevent command overlap.
    final boolean plistActive = configuration.isPlistEnabled()
        && getClusterProxyService() != null && getClusterProxyService().isMultiProxy();
    registerCommand(configuration.isGlistEnabled() && !plistActive, GlistCommand::new);
    registerCommand(configuration.isPlistEnabled(), PlistCommand::new);
    registerCommand(configuration.isPingEnabled(), PingCommand::new);
    registerCommand(configuration.isSendEnabled(), SendCommand::new);
    registerCommand(configuration.isHubEnabled(), HubCommand::new);
    registerCommand(configuration.getQueue().isEnabled(), QueueAdminCommand::new);
    registerCommand(configuration.getQueue().isEnabled(), LeaveQueueCommand::new);
    registerCommand(configuration.isServerEnabled(), ServerCommand::new);

    // /<server_name> commands
    for (Map.Entry<String, List<String>> entry : configuration.getSlashServers().entrySet()) {
      String serverName = entry.getKey();
      List<String> commandLabels = entry.getValue();

      for (String commandLabel : commandLabels) {
        registerCommand(SlashServerCommand.factory(serverName, commandLabel));
      }
    }

    // Proxy command aliases
    for (Map.Entry<String, List<String>> entry : configuration.getProxyCommandAliases().entrySet()) {
      String alias = entry.getKey();
      List<String> commands = entry.getValue();

      if (commandManager.hasCommand(alias)) {
        LOGGER.warn("Proxy command alias '{}' conflicts with existing command, skipping", alias);
        continue;
      }

      ProxyAliasCommand proxyAliasCommand = new ProxyAliasCommand(this, alias, commands);
      commandManager.register(
          commandManager.metaBuilder(alias)
              .plugin(VelocityVirtualPlugin.INSTANCE)
              .build(),
          proxyAliasCommand
      );
    }
  }

  private void registerCommand(Function<VelocityServer, ? extends BuiltinCommand> commandConstructor) {
    BuiltinCommand command = commandConstructor.apply(this);
    if (commandManager.hasCommand(command.label())) {
      LOGGER.debug("Not registering built-in command /{}, command already exists.", command.label());
      return;
    }

    BrigadierCommand brigadierCommand = command.build();
    if (brigadierCommand == null) {
      LOGGER.debug("Not registering built-in command /{}, returned null.", command.label());
      return;
    }

    if (!brigadierCommand.getNode().getName().equals(command.label())) {
      throw new IllegalStateException("BuiltinCommand#label and BrigadierCommand node name mismatch.");
    }

    String[] aliases = findAliases(command);

    commandManager.register(
            commandManager.metaBuilder(brigadierCommand)
                    .aliases(aliases)
                    .plugin(VelocityVirtualPlugin.INSTANCE)
                    .build(),
            brigadierCommand
    );

    registeredBuiltinCommands.add(command);

    LOGGER.debug("Registered built-in command /{}", command.label());
  }

  private void registerCommand(boolean condition, Function<VelocityServer, ? extends BuiltinCommand> commandConstructor) {
    if (condition) {
      registerCommand(commandConstructor);
    }
  }

  private String[] findAliases(BuiltinCommand command) {
    List<String> aliases = new ArrayList<>(command.aliases());

    List<String> configuredAliases = configuration.getCommandAliases().get(command.label());
    if (configuredAliases != null) {
      aliases.addAll(configuredAliases);
    }

    return aliases.toArray(String[]::new);
  }

  /**
   * Shuts down the proxy, kicking players with the specified reason.
   *
   * @param explicitExit whether the user explicitly shut down the proxy
   * @param reason       message to kick online players with
   */
  public void shutdown(final boolean explicitExit, final Component reason) {
    if (eventManager == null || pluginManager == null || cm == null || scheduler == null) {
      throw new AssertionError();
    }

    if (!shutdownInProgress.compareAndSet(false, true)) {
      return;
    }

    Runnable shutdownProcess = () -> {
      startedShutdown = true;
      console.stopping();
      LOGGER.info("Shutting down the proxy...");

      // A drain keeps its mark and its refusal of logins, but its passes stop: the transfer below
      // hands everyone over, and a pass beside it would release and send some players twice.
      if (proxyDrain != null) {
        proxyDrain.stopPasses();
      }

      final ObservabilityService runningObservability = observability;
      if (runningObservability != null) {
        runningObservability.close();
      }

      // Stop accepting new connections, but keep DNS available to pre-shutdown handlers.
      cm.closeEndpoints(true);

      try {
        eventManager.fire(new ProxyPreShutdownEvent())
            .toCompletableFuture()
            .get(PRE_SHUTDOWN_TIMEOUT, TimeUnit.SECONDS);
      } catch (TimeoutException ignored) {
        LOGGER.warn("Your plugins took over {} seconds during pre shutdown.", PRE_SHUTDOWN_TIMEOUT);
      } catch (ExecutionException ee) {
        LOGGER.error("Exception in ProxyPreShutdownEvent handler; continuing shutdown.", ee);
      } catch (InterruptedException ignored) {
        Thread.currentThread().interrupt();
        LOGGER.warn("Interrupted while waiting for ProxyPreShutdownEvent; continuing shutdown.");
      }

      cm.shutdown();

      ImmutableList<@NotNull ConnectedPlayer> players = ImmutableList.copyOf(connectionsByUuid.values());
      ImmutableList<@NotNull UUID> playerUuids = ImmutableList.copyOf(connectionsByUuid.keySet());

      if (!getConfiguration().isAcceptTransfers()) {
        for (ConnectedPlayer player : players) {
          player.disconnect(reason);
        }
      } else {
        final ProxyAddress chosen = getProxyAddressToUse();
        if (chosen == null) {
          for (ConnectedPlayer player : players) {
            player.disconnect(reason);
          }
        } else {
          releaseRedisPlayers();
          try {
            LOGGER.log(Level.INFO, "Transferring all players to new proxy...");
            Thread.sleep(1000);
          } catch (InterruptedException e) {
            throw new RuntimeException(e);
          }

          for (ConnectedPlayer player : players) {
            if (player.getProtocolVersion().noLessThan(ProtocolVersion.MINECRAFT_1_20_5)) {
              player.transferToHost(new InetSocketAddress(chosen.ip(), chosen.port()));
            } else {
              player.disconnect(reason);
            }
          }
        }
      }

      try {
        boolean timedOut = false;

        try {
          // Wait for the connections finish tearing down, this
          // makes sure that all the disconnect events are being fired

          CompletableFuture<Void> playersTeardownFuture = CompletableFuture.allOf(players.stream()
                  .map(ConnectedPlayer::getTeardownFuture)
                  .toArray(CompletableFuture[]::new));

          playersTeardownFuture.get(10, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
          timedOut = true;
        } catch (ExecutionException e) {
          timedOut = true;
          LOGGER.error("Exception while tearing down player connections", e);
        }

        eventManager.fire(new ProxyShutdownEvent()).join();

        timedOut = !scheduler.shutdown() || timedOut;

        if (timedOut) {
          LOGGER.error("Your plugins took over 10 seconds to shut down.");
        }
      } catch (InterruptedException e) {
        // Not much we can do about this...
        Thread.currentThread().interrupt();
      }

      if (this.queueManager != null) {
        playerUuids.forEach(u -> this.queueManager.removePlayerEntirely(u));
        this.queueManager.teardown();
      }

      // Shut down the btc:bridge channel and its listeners
      if (this.bridgeChannel != null) {
        this.bridgeChannel.shutdown();
      }

      shutdownRedis();

      final ScheduledTask snapshots = this.knownSourcesTask;
      if (snapshots != null) {
        snapshots.cancel();
        saveKnownSources(this.knownSourcesFile);
      }

      // Shut down PostgreSQL storage if it is enabled, stopping the heartbeat first so
      // that it can never run against an already closed storage service.
      if (this.storageHeartbeatTask != null) {
        this.storageHeartbeatTask.cancel();
      }
      if (this.storageService != null) {
        this.storageService.shutdown();
      }
      if (this.postgresPool != null) {
        this.postgresPool.shutdown();
      }

      PermissionResolverAdapterFactory.shutdown();

      // Log4j's and JLine's own shutdown hooks are disabled; stop logging and restore the terminal.
      ConsoleShutdown.shutdown();

      shutdown = true;

      if (explicitExit) {
        System.exit(0);
      }
    };

    if (explicitExit) {
      Thread thread = new Thread(shutdownProcess);
      thread.start();
    } else {
      shutdownProcess.run();
    }
  }

  /**
   * Calls {@link #shutdown(boolean, Component)} with the default reason "Proxy shutting down.".
   *
   * @param explicitExit whether the user explicitly shut down the proxy
   */
  public void shutdown(final boolean explicitExit) {
    shutdown(explicitExit, Component.translatable("velocity.kick.shutdown"));
  }

  @Override
  public void shutdown(final Component reason) {
    shutdown(true, reason);
  }

  @Override
  public void shutdown() {
    shutdown(true);
  }

  /**
   * Shuts down the Redis module started at boot, if any. Follows the instance, not the current
   * flag: a reload can enable Redis without starting it, or disable it while it runs. A failure
   * here (Redis unreachable) must not skip the rest of the proxy shutdown.
   */
  void shutdownRedis() {
    if (this.redis == null) {
      return;
    }
    try {
      this.redis.shutdown();
    } catch (RuntimeException e) {
      LOGGER.error("Redis did not shut down cleanly; other proxies will reap this one", e);
    }
  }

  /**
   * Drops this proxy's player entries in one round trip before the players are transferred, so
   * the receiving proxy does not refuse them as already connected here. Then stops this proxy's
   * heartbeat, so anything it still leaves in Redis can be reaped by the others.
   */
  private void releaseRedisPlayers() {
    try {
      this.redis.getPlayerService().releaseAll();
    } catch (RuntimeException e) {
      LOGGER.error("Could not release this proxy's players in Redis before the transfer", e);
    }
    try {
      this.redis.getProxyService().stopHeartbeat();
    } catch (RuntimeException e) {
      LOGGER.error("Could not stop this proxy's heartbeat after releasing its players", e);
    }
  }

  private @Nullable ProxyAddress getProxyAddressToUse() {
    if (!this.getClusterProxyService().isMultiProxy()) {
      return null;
    }

    return chooseTransferTarget(getConfiguration().getProxyAddresses(), getProxyId(),
        getConfiguration().getDynamicProxyFilter(),
        proxyId -> redis.getProxyService().isTransferTarget(proxyId),
        playersPerProxy(redis.getPlayerService().getCachedEntries(),
            proxyId -> redis.getPlayerService().getPlayerEntriesOnProxy(proxyId).size()));
  }

  /**
   * Counts players per proxy from the cluster snapshot, one pass for every candidate, instead of
   * one Redis read each.
   *
   * @param cached the entries of the last snapshot, empty if it is missing or stale
   * @param fromRedis counts one proxy's players in Redis, used only without a usable snapshot
   * @return the count of a proxy's players
   */
  static ToIntFunction<String> playersPerProxy(final Optional<List<PlayerEntry>> cached,
                                               final ToIntFunction<String> fromRedis) {
    if (cached.isEmpty()) {
      return fromRedis;
    }
    final Map<String, Long> counts = cached.get().stream().collect(Collectors.groupingBy(
        entry -> entry.getProxyId().toLowerCase(Locale.ROOT), Collectors.counting()));
    return proxyId -> counts.getOrDefault(proxyId.toLowerCase(Locale.ROOT), 0L).intValue();
  }

  /**
   * Builds the drain of this proxy. Without Redis it only refuses logins: there is no peer to
   * hand players to, and nobody to tell.
   */
  private ProxyDrain createProxyDrain() {
    final ProxyDrain.Cluster cluster = new ProxyDrain.Cluster() {
      @Override
      public void publishMark(final boolean draining) {
        if (redis != null) {
          redis.getProxyService().setDraining(draining);
        }
      }

      @Override
      public @Nullable InetSocketAddress pickTarget() {
        // Same rule as the shutdown: the cluster must accept transfers, or the peers refuse them.
        final ProxyAddress chosen = getConfiguration().isAcceptTransfers()
            ? getProxyAddressToUse() : null;
        return chosen == null ? null : new InetSocketAddress(chosen.ip(), chosen.port());
      }

      @Override
      public boolean releasePlayers(final Collection<UUID> players) {
        return redis == null || redis.getPlayerService().releaseForTransfer(players);
      }

      @Override
      public void keepPlayers(final Collection<UUID> players) {
        if (redis != null) {
          redis.getPlayerService().keepPlayers(players);
        }
      }
    };
    return new ProxyDrain(cluster, () -> List.copyOf(connectionsByUuid.values()), task -> {
      final ScheduledTask scheduled = scheduler.buildTask(VelocityVirtualPlugin.INSTANCE, task)
          .repeat(ProxyDrain.BATCH_INTERVAL).schedule();
      return scheduled::cancel;
    });
  }

  /**
   * The drain of this proxy.
   *
   * @return the drain, idle until a command starts it
   */
  public ProxyDrain getProxyDrain() {
    return proxyDrain;
  }

  /**
   * Picks the proxy that receives this proxy's players on shutdown.
   *
   * @param configured the configured proxy addresses
   * @param selfId this proxy's id, never chosen
   * @param filter how to rank the candidates
   * @param isAlive whether a proxy still beats its heartbeat
   * @param playersOn the number of players on a proxy
   * @return the target, or {@code null} for none, including when Redis cannot be read
   */
  static @Nullable ProxyAddress chooseTransferTarget(final Collection<ProxyAddress> configured,
                                                     final String selfId,
                                                     final DynamicProxyFilterMode filter,
                                                     final Predicate<String> isAlive,
                                                     final ToIntFunction<String> playersOn) {
    if (filter == DynamicProxyFilterMode.NONE) {
      return null;
    }
    // Runs inside shutdown: a Redis that does not answer must not abort it.
    try {
      return rankTransferTargets(configured, selfId, filter, isAlive, playersOn);
    } catch (RuntimeException e) {
      LOGGER.error("Could not pick a proxy to transfer players to; disconnecting them instead", e);
      return null;
    }
  }

  private static @Nullable ProxyAddress rankTransferTargets(final Collection<ProxyAddress> configured,
                                                            final String selfId,
                                                            final DynamicProxyFilterMode filter,
                                                            final Predicate<String> isAlive,
                                                            final ToIntFunction<String> playersOn) {
    List<ProxyAddress> addresses = new ArrayList<>(configured);
    addresses.removeIf(address -> selfId.equalsIgnoreCase(address.proxyId())
        || !isAlive.test(address.proxyId()));

    if (addresses.isEmpty()) {
      return null;
    }

    switch (filter) {
      case FIRST_FOUND -> {
        // Don't sort
      }
      case MOST_EMPTY -> {
        // Sort to get most empty first
        addresses.sort(Comparator.comparingInt(address -> playersOn.applyAsInt(address.proxyId())));
      }
      case LEAST_EMPTY -> {
        // Sort to get least empty first
        addresses.sort(Comparator.<ProxyAddress>comparingInt(
            address -> playersOn.applyAsInt(address.proxyId())).reversed());
      }
      default -> {
        throw new IllegalStateException("Invalid filter '" + filter + "'.");
      }
    }

    return addresses.getFirst();
  }

  @Override
  public void closeListeners() {
    this.cm.closeEndpoints(false);
  }

  public HttpClient createHttpClient() {
    return cm.createHttpClient();
  }

  public HttpClient getSharedHttpClient() {
    return cm.getSharedHttpClient();
  }

  public @MonotonicNonNull Ratelimiter<InetAddress> getIpAttemptLimiter() {
    return ipAttemptLimiter;
  }

  /**
   * The pre-handshake checks of the current configuration.
   *
   * @return the checks, rebuilt on reload
   */
  public ConnectionAdmission getConnectionAdmission() {
    return connectionAdmission;
  }

  public AdmissionStats getAdmissionStats() {
    return admissionStats;
  }

  /**
   * The attack mode of this proxy: owned here, not by a plugin, so that the core can tighten its
   * own deadlines and limits, and so that a configuration reload keeps its state.
   *
   * @return the attack mode, normal until the thresholds are reached or a command switches it on
   */
  public AttackMode getAttackMode() {
    return attackMode;
  }

  public @MonotonicNonNull Ratelimiter<UUID> getCommandRateLimiter() {
    return commandRateLimiter;
  }

  public @MonotonicNonNull Ratelimiter<UUID> getTabCompleteRateLimiter() {
    return tabCompleteRateLimiter;
  }

  /**
   * Checks if the {@code connection} can be registered with the proxy.
   *
   * @param connection the connection to check
   * @return {@code true} if we can register the connection, {@code false} if not
   */
  public boolean canRegisterConnection(final ConnectedPlayer connection) {
    // When kick-existing-players is enabled, skip duplicate checks here.
    // registerConnection() handles kicking the existing player and enforcing IP rules.
    if (configuration.isKickExistingPlayers()) {
      return true;
    }

    String lowerName = connection.getUsername().toLowerCase(Locale.US);

    if (connectionsByName.containsKey(lowerName)) {
      return false;
    }

    return !connectionsByUuid.containsKey(connection.getUniqueId());
  }

  /**
   * Attempts to register the {@code connection} with the proxy.
   *
   * @param connection the connection to register
   * @return {@code true} if we registered the connection, {@code false} if not
   */
  public boolean registerConnection(final ConnectedPlayer connection) {
    String lowerName = connection.getUsername().toLowerCase(Locale.US);

    if (!this.configuration.isKickExistingPlayers()) {
      // Standard behavior: block duplicate connections
      if (connectionsByName.containsKey(lowerName)) {
        return false;
      }

      connectionsByName.put(lowerName, connection);

      if (connectionsByUuid.putIfAbsent(connection.getUniqueId(), connection) != null) {
        connectionsByName.remove(lowerName, connection);
        return false;
      }

      return true;
    }

    // kick-existing-players is enabled. Kick the existing session so the new one can take over.
    // When kick-existing-players-check-ip is also enabled, only kick if the new connection comes
    // from the same IP address.
    ConnectedPlayer existingByUuid = connectionsByUuid.get(connection.getUniqueId());
    if (existingByUuid != null) {
      if (this.configuration.isKickExistingPlayersCheckIp()) {
        InetAddress newIp = connection.getRemoteAddress().getAddress();
        InetAddress existingIp = existingByUuid.getRemoteAddress().getAddress();
        if (!newIp.equals(existingIp)) {
          // Different IP with same UUID: protect the existing player, deny the new connection.
          return false;
        }
      }
      existingByUuid.disconnect(Component.translatable("multiplayer.disconnect.duplicate_login"));
    }

    // Also check for a username conflict whose UUID differs from the one above.
    ConnectedPlayer existingByName = connectionsByName.get(lowerName);
    if (existingByName != null && existingByName != existingByUuid) {
      if (this.configuration.isKickExistingPlayersCheckIp()) {
        InetAddress newIp = connection.getRemoteAddress().getAddress();
        InetAddress existingIp = existingByName.getRemoteAddress().getAddress();
        if (!newIp.equals(existingIp)) {
          return false;
        }
      }
      existingByName.disconnect(Component.translatable("multiplayer.disconnect.duplicate_login"));
    }

    connectionsByName.put(lowerName, connection);
    connectionsByUuid.put(connection.getUniqueId(), connection);

    return true;
  }

  /**
   * Unregisters the given player from the proxy.
   *
   * @param connection the connection to unregister
   */
  public void unregisterConnection(final ConnectedPlayer connection) {
    connectionsByName.remove(connection.getUsername().toLowerCase(Locale.US), connection);
    connectionsByUuid.remove(connection.getUniqueId(), connection);
    connection.disconnected();

    if (this.sessionId != null && connectionsByUuid.isEmpty()) {
      synchronized (this.sessionIdLock) {
        if (connectionsByUuid.isEmpty()) {
          this.sessionId = null;
        }
      }
    }
  }

  /**
   * Returns the metrics session ID for this proxy, generating one if none is currently active. The
   * ID is shared by every player connected during a populated period and is regenerated once the
   * proxy empties. This mirrors the behaviour of a vanilla server, which sends the ID to clients
   * in the login success packet since Minecraft 26.2.
   *
   * @return the current session ID
   */
  public UUID getSessionId() {
    UUID uuid = this.sessionId;
    if (uuid != null) {
      return uuid;
    }

    synchronized (this.sessionIdLock) {
      uuid = this.sessionId;
      if (uuid == null) {
        uuid = UUID.randomUUID();
        this.sessionId = uuid;
      }

      return uuid;
    }
  }

  @Override
  public Optional<ConnectedPlayer> getPlayer(final String username) {
    Preconditions.checkNotNull(username, "username");

    return Optional.ofNullable(connectionsByName.get(username.toLowerCase(Locale.US)));
  }

  @Override
  public Optional<ConnectedPlayer> getPlayer(final UUID uuid) {
    Preconditions.checkNotNull(uuid, "uuid");
    return Optional.ofNullable(connectionsByUuid.get(uuid));
  }

  @Override
  public Collection<ConnectedPlayer> matchPlayer(final String partialName) {
    Objects.requireNonNull(partialName);

    return getAllPlayers().stream().filter(p -> p.getUsername()
            .regionMatches(true, 0, partialName, 0, partialName.length()))
        .collect(Collectors.toList());
  }

  @Override
  public Collection<VelocityRegisteredServer> matchServer(final String partialName) {
    Objects.requireNonNull(partialName);

    return getAllServers().stream().filter(s -> s.getServerInfo().getName()
            .regionMatches(true, 0, partialName, 0, partialName.length()))
        .collect(Collectors.toList());
  }

  @Override
  public Collection<ConnectedPlayer> getAllPlayers() {
    return ImmutableList.copyOf(connectionsByUuid.values());
  }

  @Override
  public int getPlayerCount() {
    return clusterPlayerService.getTotalPlayerCount();
  }

  /**
   * Gets the number of players currently connected to the proxy.
   * Regardless of if Redis is enabled or not, this returns the local
   * player count only.
   *
   * @return the number of locally connected players
   */
  public int getLocalPlayerCount() {
    return connectionsByUuid.size();
  }

  @Override
  public Optional<VelocityRegisteredServer> getServer(final String name) {
    return servers.getServer(name);
  }

  @Override
  public Collection<VelocityRegisteredServer> getAllServers() {
    return servers.getAllServers();
  }

  @Override
  public VelocityRegisteredServer createRawRegisteredServer(final ServerInfo server) {
    return servers.createRawRegisteredServer(server);
  }

  @Override
  public VelocityRegisteredServer registerServer(final ServerInfo server) {
    // The plugin entry point: the servers of velocity.toml go through ServerMap directly.
    if (getConnectionAdmission().checkBackend(server.getName(), server.getAddress())
        == HandshakeHosts.Verdict.REFUSE) {
      throw new IllegalArgumentException("Backend " + server.getName() + " at "
          + server.getAddress() + " is outside backend-allowed-networks");
    }
    return servers.register(server);
  }

  @Override
  public void unregisterServer(final ServerInfo server) {
    servers.unregister(server);
  }

  @Override
  public VelocityConsole getConsoleCommandSource() {
    return console;
  }

  @Override
  public PluginManager getPluginManager() {
    return pluginManager;
  }

  @Override
  public VelocityEventManager getEventManager() {
    return eventManager;
  }

  @Override
  public VelocityScheduler getScheduler() {
    return scheduler;
  }

  @Override
  public VelocityChannelRegistrar getChannelRegistrar() {
    return channelRegistrar;
  }

  @Override
  public boolean isShuttingDown() {
    return shutdownInProgress.get();
  }

  @Override
  public InetSocketAddress getBoundAddress() {
    if (configuration == null) {
      throw new IllegalStateException(
          "No configuration"); // even though you'll never get the chance... heh, heh
    }

    return configuration.getBind();
  }

  @Override
  public @NonNull Iterable<? extends Audience> audiences() {
    Collection<ConnectedPlayer> connectedPlayers = getAllPlayers();

    Collection<Audience> audiences = new ArrayList<>(connectedPlayers.size() + 1);
    audiences.add(console);
    audiences.addAll(connectedPlayers);

    return audiences;
  }

  /**
   * Returns a Gson instance for use in serializing server ping instances.
   *
   * @param version the protocol version in use
   * @return the Gson instance
   */
  public static Gson getPingGsonInstance(final ProtocolVersion version) {
    if (version == ProtocolVersion.UNKNOWN
        || version.noLessThan(ProtocolVersion.MINECRAFT_1_20_3)) {
      return MODERN_PING_SERIALIZER;
    }

    if (version.noLessThan(ProtocolVersion.MINECRAFT_1_16)) {
      return PRE_1_20_3_PING_SERIALIZER;
    }

    return PRE_1_16_PING_SERIALIZER;
  }

  @Override
  public ResourcePackInfo.Builder createResourcePackBuilder(final String url) {
    return new VelocityResourcePackInfo.BuilderImpl(url);
  }

  public final Logger getLogger() {
    return LOGGER;
  }

  /**
   * Check whether the queue system is enabled for the proxy.
   *
   * @return true if the queue system is enabled, otherwise false
   */
  @Override
  public boolean isQueueEnabled() {
    return this.configuration.getQueue().isEnabled();
  }

  /**
   * Gets the cluster player service.
   *
   * @return the cluster player service
   */
  @Override
  public VelocityClusterPlayerService getClusterPlayerService() {
    return clusterPlayerService;
  }

  /**
   * Gets the cluster proxy service.
   *
   * @return the cluster proxy service
   */
  @Override
  public VelocityClusterProxyService getClusterProxyService() {
    return clusterProxyService;
  }

  /**
   * Check whether the redis system is enabled for the proxy.
   *
   * @return true if the redis system is enabled, otherwise false
   */
  public boolean isRedisEnabled() {
    return this.configuration.getRedis().isEnabled();
  }

  /**
   * Returns the proxy id for the current proxy from the proxy configuration.
   *
   * @return the proxy id for the current proxy
   */
  public String getProxyId() {
    if (this.configuration.getRedis().isEnabled()) {
      return this.configuration.getRedis().getProxyId();
    }

    return "single_proxy";
  }
}
