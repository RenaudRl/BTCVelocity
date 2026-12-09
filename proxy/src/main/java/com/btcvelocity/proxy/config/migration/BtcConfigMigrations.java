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

package com.btcvelocity.proxy.config.migration;

import com.btcvelocity.proxy.bridge.BackendCircuitBreaker;
import com.btcvelocity.proxy.security.PluginChannels;
import com.velocitypowered.proxy.config.migration.ConfigurationMigration;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class BtcConfigMigrations {

  public static List<ConfigurationMigration> createBtcMigrations() {
    return List.of(
        // root
        migration(
            "Whether chat signing should be enforced. If disabled, backend servers MUST disable chat signing.",
            "enforce-chat-signing",
            true
        ),
        migration(
            "Should tell client that proxy doesn't report chat messages? (useful for NoChatReports mod).",
            "prevents-chat-reports",
            false
        ),
        migration(
            "If false, disables processing of header and footer translations for better performance.",
            "translate-header-footer",
            true
        ),
        migration(
            "If true, a message is pasted in console displaying whether a user joined on an unsupported version.\n"
                + "This corresponds with the \"minimum-version\" and \"modern-forwarding-needs-new-client\" values.",
            "log-minimum-version",
            false
        ),
        migration(
            "Modify the minimum version, so the proxy blocks out users on the wrong version, rather than the backend server.\n"
                + "Modern forwarding supports 1.13, at minimum. Set this to 1.13 or above if you are using modern forwarding.",
            "minimum-version",
            "1.7.2"
        ),
        migration(
            "Modify the maximum version, so the proxy blocks out users on the wrong version, rather than the backend server.\n"
                + "Set to UNBOUNDED for no maximum version (default behavior).",
            "maximum-version",
            "UNBOUNDED"
        ),
        migration(
            "If true, disables handling of inbound Forge handshakes.",
            "disable-forge",
            false
        ),
        migration(
            "If enabled (default is false), kick-existing-players will only kick the existing session when\n"
                + "the new connection originates from the same IP address. A duplicate UUID from a different IP\n"
                + "is denied instead of displacing the existing player. This makes kick-existing-players safe for\n"
                + "offline mode by restricting it to reconnect-after-drop scenarios.\n"
                + "It is recommended to set kick-existing-players-check-ip to true when enabling kick-existing-players\n"
                + "in offline mode.",
            "kick-existing-players-check-ip",
            false
        ),
        migration(
            "If false, disables logging for offline player connections.",
            "log-offline-connections",
            true
        ),
        migration(
            "Enables logging of player connections and by default, still displays\n"
                + "player disconnections and initial connections.",
            "log-player-connections",
            true
        ),
        migration(
            "Enables logging of player disconnection and by default, still displays\n"
                + "player connections and initial connections.",
            "log-player-disconnections",
            true
        ),

        // [commands]
        migration("Velocity Command Registration", "commands.server-enabled", true),
        migration(null, "commands.glist-enabled", true),
        migration(null, "commands.send-enabled", true),
        migration("Velocity-CTD Command Registration", "commands.alert-enabled", true),
        migration(null, "commands.alertraw-enabled", true),
        migration(null, "commands.find-enabled", true),
        migration(null, "commands.hub-enabled", true),
        migration(null, "commands.ping-enabled", true),
        migration(null, "commands.plist-enabled", true),
        migration(null, "commands.transfer-enabled", true),
        migration(
            "Whether to use the default \"/server\" output, or whether to override it "
                + "with the \"velocity.command.server.usage\" key.",
            "commands.override-server-command-usage",
            false
        ),

        // [servers]
        migration(
            "Sends you to the first available fallback server, the least populated\n"
                + " fallback server, or the most populated fallback server.\n"
                + " Available options: \"first_available\", \"least_populated\", \"most_populated\"",
            "servers.dynamic-fallbacks-filter",
            "first_available"
        ),
        migration(
            "The list of aliases for the \"/server\" command when the queue system is enabled.",
            "servers.server-aliases",
            List.of("joinqueue", "queue")
        ),

        // [command-aliases]
        migration(
            "What commands should have aliases for simpler execution that\n"
                + " do not already have a more advanced function or implementation.",
            "command-aliases.hub",
            List.of("lobby", "return")
        ),

        // [proxy-command-aliases]
        migration(
            "Proxy command aliases create new commands that execute other commands when invoked.\n"
                + " This is similar to Bukkit's commands.yml functionality.\n"
                + " Adding multiple aliases executes multiple commands.",
            "proxy-command-aliases.examplealias",
            List.of("velocity help")
        ),

        // [advanced]
        migration(
            "Enables the execution of illegal characters in chat and only allows\n"
                + " or denies illegal characters that are executed through the proxy.",
            "advanced.allow-illegal-characters-in-chat",
            false
        ),
        migration(
            "Modifies the server brand that displays in your debug menu.\n"
                + " Supports placeholders: {protocol-min}, {protocol-max}, {protocol}, {backend-brand},\n"
                + " {backend-brand-custom}, {proxy-brand}, {proxy-brand-custom}, {proxy-version},\n"
                + " {proxy-vendor}, {server-connected}.",
            "advanced.server-brand",
            "{backend-brand} ({proxy-brand})"
        ),
        migration(
            "Modifies the brand and server version that displays in the multiplayer menu and status pingers.\n"
                + " Supports placeholders: {protocol-min}, {protocol-max}, {protocol}, {proxy-brand},\n"
                + " {proxy-brand-custom}, {proxy-version}, {proxy-vendor}, {player-count}, {max-players}.",
            "advanced.fallback-version-ping",
            "{proxy-brand} {protocol-min}-{protocol-max}"
        ),
        migration(
            "Instead of \"fallback-version-ping\" exclusively returning when the user is on an unsupported\n"
                + " version, it is returned regardless of their version and can be used to customize\n"
                + " the player count/max line freely.",
            "advanced.always-fallback-ping",
            false
        ),
        migration(
            "Replaces what is returned for both the server brand and fallback version pinger.",
            "advanced.custom-brand-proxy",
            "Velocity"
        ),
        migration(
            "Replaces what is returned as the server brand for the user's client.",
            "advanced.custom-brand-backend",
            "Paper"
        ),
        migration(
            "Seconds the server list ping response is kept, per client protocol version and forced host\n"
                + " (all hosts that match no forced host share one entry).\n"
                + " The time is counted from the build and never extended. 0 or -1 turns the cache off.\n"
                + " Pings no longer reach the backends, the cluster counts or ProxyPingEvent plugins on each\n"
                + " request. A plugin that reads event.getConnection() in ProxyPingEvent (address, rate, ban) sees\n"
                + " only the connection that builds the response: turn the cache off for such a plugin.\n"
                + " 3 to 10 is a good value against ping floods.",
            "advanced.status-cache-ttl",
            0
        ),
        migration(
            "Passive circuit breaker on backends. Nothing is probed: it watches the connections the proxy makes\n"
                + " for its players. When this many different players have failed to connect to one backend within\n"
                + " the window below (at least 2; a success resets the count to zero), routing plugins\n"
                + " that choose a destination avoid that backend for the open delay, then try it again: the next\n"
                + " success clears it, a failure of a new player avoids it again. One player failing over and over\n"
                + " never opens it. A backend that answers and refuses the player (full, whitelist) is not a failure.\n"
                + " Servers are never removed from the proxy. The state is per proxy: it is not shared through Redis,\n"
                + " each proxy learns from the connections it makes itself.\n"
                + " 0 turns it off, and it is off by default: 3 is the value to use once the behaviour has been\n"
                + " validated on the bench. Read at startup.",
            "advanced.backend-circuit-failures",
            BackendCircuitBreaker.DEFAULT_FAILURES
        ),
        migration(
            "Seconds in which the failed connections are counted.",
            "advanced.backend-circuit-window-seconds",
            BackendCircuitBreaker.DEFAULT_WINDOW_SECONDS
        ),
        migration(
            "Seconds a backend is avoided before it is tried again.",
            "advanced.backend-circuit-open-seconds",
            BackendCircuitBreaker.DEFAULT_OPEN_SECONDS
        ),
        migration(
            "What to do with a connection whose handshake host is neither in handshake-allowed-hosts nor a\n"
                + " forced host. Scanners arrive with the IP address as the host.\n"
                + " \"off\" checks nothing (default). \"observe\" lets everyone in, counts the unlisted hosts\n"
                + " (btc_proxy_admission_total) and logs each new one once: run it first, read the list, then\n"
                + " switch to \"enforce\", which closes the connection without an answer. Enforce is refused at\n"
                + " startup if handshake-allowed-hosts is empty (forced hosts do not count).\n"
                + " The host is not always what the player typed: with an SRV record it is the record's target,\n"
                + " and a cluster transfer connects to the target proxy's IP address, which must be listed.\n"
                + " The TRANSFER intent is NOT exempted. The Geyser listener is never judged. The comparison\n"
                + " ignores case, the DNS root dot and the Forge marker after the host. A legacy (1.6) ping is\n"
                + " judged too; the oldest ones carry no host and are refused by enforce.",
            "advanced.handshake-host-filter",
            "off"
        ),
        migration(
            "Exact host names or addresses, no port, no wildcard, no network: an entry with a port, '*' or\n"
                + " '/' never matches and is warned about. An IPv6 address literal is accepted, without\n"
                + " brackets (\"2001:db8::1\"). Forced hosts are also allowed but do not replace this list in\n"
                + " enforce mode. List the public names, the SRV targets, the IP address of this proxy that\n"
                + " cluster transfers use, and what staff and health checks connect with.",
            "advanced.handshake-allowed-hosts",
            List.of()
        ),
        migration(
            "What to do with a plugin message a client sends on a channel that is not in plugin-channel-allowed\n"
                + " and that no proxy plugin registered (those go through PluginMessageEvent); it is otherwise\n"
                + " relayed untouched to the backend.\n"
                + " \"off\" checks nothing. \"observe\" (default) relays everything, counts the unlisted channels\n"
                + " (btc_proxy_admission_total, result channel_observed) and logs each new one once: run it first,\n"
                + " read the list, then switch to \"enforce\", which drops the message (the connection stays\n"
                + " open) and counts it (channel_refused). Enforce is refused at startup if plugin-channel-allowed\n"
                + " is empty. Applies to the configuration and the play phase. Keep \"minecraft:*\" in the list: the\n"
                + " configuration phase relays minecraft:register through the same check.",
            "advanced.plugin-channel-filter",
            "observe"
        ),
        legacyDefaultMigration(
            "Channels a client may use: \"namespace:path\", or \"namespace:*\" for a whole namespace (a star only\n"
                + " as the last character). Default: vanilla, Floodgate and Geyser. No \"btc:*\": the btc: channels\n"
                + " only flow between the backends and the proxy, a client must not write on them. Add what your\n"
                + " clients' mods send (for example \"worldedit:cui\") once observe has shown it.",
            "advanced.plugin-channel-allowed",
            PluginChannels.DEFAULT_ALLOWED,
            // A file that still holds the former default exactly is moved to the new one.
            PluginChannels.FORMER_DEFAULT_ALLOWED
        ),
        migration(
            "What to do with a backend that a plugin registers at run time (ProxyServer#registerServer, which is\n"
                + " what btc-cloudnet-registry does with the services CloudNet publishes) when its address is outside\n"
                + " backend-allowed-networks. The servers of this file are never judged.\n"
                + " \"off\" checks nothing. \"observe\" (default) registers everything, counts the outside addresses\n"
                + " (btc_proxy_admission_total, result backend_observed) and logs each backend once. \"enforce\"\n"
                + " refuses the registration (the plugin gets an IllegalArgumentException) and counts it\n"
                + " (backend_refused). The address must be a literal: a host name is never looked up and counts as\n"
                + " outside. Enforce is refused at startup if backend-allowed-networks is empty. Only registrations\n"
                + " made after a (re)load are judged.",
            "advanced.backend-address-filter",
            "observe"
        ),
        migration(
            "Networks the backends may live in (address or CIDR, never a host name; at most /8 for IPv4), for\n"
                + " example [\"10.20.0.0/16\"]. EMPTY (default) accepts every address, as the proxy did before this\n"
                + " key existed: a warning at startup says so in \"observe\", and \"enforce\" is refused at startup.",
            "advanced.backend-allowed-networks",
            List.of()
        ),
        migration(
            "New connections a single source may open per connection-rate-window-ms, status pings included,\n"
                + " counted before the handshake is read (login-ratelimit only sees logins). The source is the\n"
                + " client address after the PROXY protocol; an IPv6 address counts as its /64. Over the limit the\n"
                + " connection is closed without an answer. 0 (default) turns it off.\n"
                + " CAUTION: behind one NAT, or a load balancer WITHOUT the PROXY protocol, all players are ONE\n"
                + " source and a low value locks them out. Leave it off unless the real client address reaches\n"
                + " the proxy; then start high (for example 20 per 10 s).",
            "advanced.connection-rate-limit",
            0
        ),
        migration(
            "Length of that window, in milliseconds.",
            "advanced.connection-rate-window-ms",
            10000
        ),
        migration(
            "Sources never limited (address or CIDR, never a host name; at most /8 for IPv4). Add the local\n"
                + " address Geyser connects from, and the one SoulFire bots use, if either runs on this network:\n"
                + " they open many connections from a single address.",
            "advanced.connection-rate-exempt",
            List.of()
        ),
        migration(
            "A connection that has not sent its handshake after this many milliseconds is closed (slow-loris\n"
                + " guard), long before read-timeout. 5000 is generous: a handshake is one small packet.\n"
                + " 0 (default) means no deadline.",
            "advanced.handshake-timeout-ms",
            0
        ),
        migration(
            "Attack mode: a switch that the connection checks read to tighten themselves while an attack\n"
                + " lasts, and that returns to normal on its own. It switches on when the signs the proxy already\n"
                + " counts (btc_proxy_admission_total: rate_limited, handshake_timeout, host_refused) come from\n"
                + " attack-trigger-count DISTINCT networks (/24 IPv4, /48 IPv6) within attack-trigger-window-seconds,\n"
                + " or on /velocity attackmode on. One client, however loud, never switches it.\n"
                + " \"off\" never switches; the command is refused. \"observe\" (default) switches, logs it and counts\n"
                + " it (result attack_mode_started, gauge btc_proxy_attack_mode) and tightens NOTHING: run it\n"
                + " first to calibrate the threshold. \"enforce\" switches and tightens.\n"
                + " Those signs only exist while their own filter or limit is on (connection-rate-limit,\n"
                + " handshake-timeout-ms, handshake-host-filter in \"enforce\"). A refused plugin channel is not\n"
                + " one: it comes from a player who is already logged in.",
            "advanced.attack-mode",
            "observe"
        ),
        migration(
            "Distinct networks (/24 IPv4, /48 IPv6) that must show a sign within attack-trigger-window-seconds\n"
                + " to switch the attack mode on. 0 (default) = never by itself: only the command switches it on.\n"
                + " At least 2 otherwise (1 would let a single client do it); start high, for example 20.",
            "advanced.attack-trigger-count",
            0
        ),
        migration(
            "Window those signs are counted in, in seconds (fixed windows, not sliding).",
            "advanced.attack-trigger-window-seconds",
            10
        ),
        migration(
            "Seconds the attack mode lasts after its last switch-on, then it returns to normal by itself.\n"
                + " A wave that goes on renews it: the return needs a calm of that length.",
            "advanced.attack-duration-seconds",
            300
        ),
        migration(
            "Handshake deadline, in milliseconds, while the attack mode enforces. Only ever tighter than\n"
                + " handshake-timeout-ms (a looser value is ignored); 0 = not tightened.",
            "advanced.attack-handshake-timeout-ms",
            2000
        ),
        migration(
            "Deadline to finish the login once the handshake is in, in milliseconds, while the attack mode\n"
                + " enforces. Only ever tighter than the usual 30 s; 0 = not tightened.",
            "advanced.attack-login-timeout-ms",
            10000
        ),
        migration(
            "Connections a single source may open per connection-rate-window-ms while the attack mode\n"
                + " enforces, status pings included, even when connection-rate-limit is 0. CAUTION: behind one NAT, or\n"
                + " a load balancer WITHOUT the PROXY protocol, all players are ONE source and this locks them out for\n"
                + " the length of the attack. 0 keeps the usual limit as it is.",
            "advanced.attack-connection-rate-limit",
            10
        ),
        migration(
            "While the attack mode enforces, refuse every connection from a network that has had no successful\n"
                + " login recently. The proxy keeps the /24 (IPv4) or /48 (IPv6) prefix of each client that finished\n"
                + " a login, never the exact address, and the set only fills while this is true: turn it on well\n"
                + " BEFORE the attack. Only the network is judged. A new player on a new network cannot join until\n"
                + " the mode returns to normal. In observe mode the connections that would be refused are only\n"
                + " counted (source_observed); enforced ones are counted as source_refused.",
            "advanced.attack-known-sources-only",
            false
        ),
        migration(
            "The most prefixes the known-sources set holds. When it is full the oldest one is forgotten.",
            "advanced.attack-known-sources-max",
            20000
        ),
        migration(
            "Hours a prefix stays known after its last successful login.",
            "advanced.attack-known-sources-ttl-hours",
            168
        ),
        migration(
            "Where the known-sources set is saved (outside the Netty event loops) and read back at startup, so\n"
                + " that a restart during an attack does not lock every player out. Prefixes and the time of their\n"
                + " last login, nothing else. Relative to the proxy's directory.",
            "advanced.attack-known-sources-file",
            "known-sources.txt"
        ),
        migration(
            "Seconds between two saves, made only if a login was seen since the last one. Also saved at\n"
                + " shutdown. Read at startup.",
            "advanced.attack-known-sources-save-seconds",
            300
        ),
        migration(
            "A player's network is only recorded once the player has stayed connected this many seconds after\n"
                + " the login (not at the login itself): otherwise a single account could fill the set with the\n"
                + " networks of an attacker just by logging in and out. 0 = recorded at the login.",
            "advanced.attack-known-source-min-play-seconds",
            300
        ),
        migration(
            "The most networks one account (UUID) may have recorded within attack-known-sources-ttl-hours: a\n"
                + " single account logging in from thousands of networks cannot poison the set. A player who uses\n"
                + " more networks than that (home, school, mobile, VPN) is only judged by the first ones.",
            "advanced.attack-known-source-max-per-account",
            3
        ),

        // [observability]
        migration(
            "Watches the Netty event loops: a loop that has not run a task for watchdog-threshold-ms is logged\n"
                + " as a warning with its thread name and stack (at most once a minute per loop), and its lag is\n"
                + " exported as a metric.",
            "observability.watchdog-enabled",
            true
        ),
        migration(
            "Event loop lag, in milliseconds, above which a loop is reported as blocked.",
            "observability.watchdog-threshold-ms",
            100
        ),
        migration(
            "Serves /metrics (Prometheus text format) and /healthz over HTTP, for a local scraper.",
            "observability.prometheus-enabled",
            false
        ),
        migration(
            "Address and port of that listener. It has no authentication, so only a loopback address\n"
                + " (127.0.0.1, [::1], localhost) is accepted: the proxy refuses to start with any other one.",
            "observability.prometheus-bind",
            "127.0.0.1:9225"
        ),

        // [redis]
        migration(
            "Should Redis be used to communicate between multiple Velocity proxies?",
            "redis.enabled",
            false
        ),
        migration(
            "What address should be used to link all Velocity functions to Redis?",
            "redis.host",
            "127.0.0.1"
        ),
        migration(null, "redis.port", 6379),
        migration(
            "Leave the username blank if you do not have a defined username for your Redis database.",
            "redis.username",
            ""
        ),
        migration(null, "redis.password", ""),
        migration(null, "redis.use-ssl", false),
        migration(
            "The ID of this proxy, only needed for multi-proxy setups.\n"
                + " Leave blank if you do not use Redis. Your server will not start if this is blank and Redis is on.",
            "redis.proxy-id",
            ""
        ),
        migration(
            "What to do with a login when Redis does not answer the duplicate-login check within 500 ms.\n"
                + " \"deny\" refuses it: a player can never be online on two proxies at once.\n"
                + " \"allow\" lets the player in unchecked, at the risk of one player holding two sessions.",
            "redis.login-check-failure",
            "deny"
        ),

        // [queue]
        migration(
            "Whether the queue system is enabled. This will fully unregister\n"
                + " all permissions, commands, and this feature as a whole.",
            "queue.enabled",
            false
        ),
        migration(
            "The list of IDs of the proxy (in order of priority) that should handle and maintain the queue.\n"
                + " Only necessary in multi-proxy setup, leave blank otherwise.",
            "queue.master-proxy-ids",
            List.of("")
        ),
        migration(
            "The list of aliases for the \"/leavequeue\" command. The command will not be registered if this list is empty.",
            "queue.leave-queue-aliases",
            List.of("leavequeue", "dequeue")
        ),
        migration(
            "The list of aliases for the \"/queueadmin\" command. The command will not be registered if this list is empty.",
            "queue.queue-admin-aliases",
            List.of("queueadmin", "qadmin")
        ),
        migration(
            "The list of servers that should not have the queue system enabled.",
            "queue.no-queue-servers",
            List.of("lobby")
        ),
        migration(
            "If the disconnect reason contains any part of this filter, it will remove the player from the queue immediately.\n"
                + " This is case-sensitive.",
            "queue.banned-reason",
            List.of("banned")
        ),
        migration(
            "Whether the user should be capable of entering multiple queues at once.",
            "queue.allow-multi-queue",
            false
        ),
        migration(
            "How long the queue system should wait before sending each user to a server (in seconds).",
            "queue.send-delay",
            1.0
        ),
        migration(
            "How long the queue should wait before resuming sending players to servers after a backend comes back online.",
            "queue.queue-delay",
            0.0
        ),
        migration(
            "How long the queue system should wait before updating or sending a new action bar, chat message, or title/subtitle.",
            "queue.message-delay",
            1.0
        ),
        migration(
            "How often to ping backend servers to check if they're online.",
            "queue.backend-ping-interval",
            1.0
        ),
        migration(
            "The number of tries a user should be sent to a server before being removed from the queue.",
            "queue.max-send-retries",
            10
        ),
        migration(
            "Whether the player should be removed from their previous queue when switching servers.",
            "queue.remove-player-on-server-switch",
            true
        ),
        migration(
            "The server that players will be moved to when they enter ANY queue.\n"
                + " When a player queues for any server, they will be automatically sent to this server.\n"
                + " While in a queue and on this server, any server switch attempts will be blocked unless\n"
                + " the player has the velocity.queue.server-switch.bypass permission.\n"
                + " This is mutually exclusive with auto-queue-servers. Leave empty to disable.",
            "queue.queue-server",
            ""
        ),
        migration(
            "The server queue(s) a player is automatically entered into on their first proxy join.\n"
                + " Can be configured as a single string or a list of strings.",
            "queue.queue-on-join",
            List.of()
        ),
        migration(
            "Whether the kick message or indicator should be shown when you have failed to queue and join a specific server.",
            "queue.forward-kick-reason",
            true
        ),
        migration(
            "Whether users can enter a queue that is paused.",
            "queue.allow-paused-queue-joining",
            false
        ),
        migration(
            "Whether users should be automatically added back to the queue of their previously connected server.",
            "queue.queue-on-shutdown",
            true
        ),
        migration(
            "If true, players sent via BungeeCord Messaging channels are queued if the server has queueing enabled.\n"
                + " If false, they bypass the queue and are sent directly to the backend.",
            "queue.override-bungee-messaging",
            true
        ),

        // [proxy-addresses]
        migration(
            "Determines which fallback proxy to send players to.\n"
                + " Available options: \"first_found\", \"most_empty\", \"least_empty\", \"none\".",
            "proxy-addresses.dynamic-proxy-filter",
            "most_empty"
        ),

        // [forced-hosts]
        migration(
            "Whether to use the configured forced hosts as fallback (try) servers\n"
                + "if a player joins through a forced host that's configured.",
            "forced-hosts.forced-host-as-fallback",
            true
        ),

        new BtcAutoQueueServersMigration()
    );
  }

  private static ConfigurationMigration migration(String comment, String key, Object defaultValue) {
    return new BtcSimpleMigration(key, defaultValue, indent(comment));
  }

  private static ConfigurationMigration legacyDefaultMigration(String comment, String key,
      Object defaultValue, Object legacyDefault) {
    return new BtcLegacyDefaultMigration(key, defaultValue, indent(comment), legacyDefault);
  }

  private static String indent(String comment) {
    if (comment == null) {
      return null;
    }
    return Stream.of(comment.split("\n"))
        .map(line -> !line.startsWith(" ") ? (" " + line) : line)
        .collect(Collectors.joining("\n"));
  }
}
