import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:cryptography/cryptography.dart';
// ignore: deprecated_member_use
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_local_notifications/flutter_local_notifications.dart';
import 'package:http/http.dart' as http;
import 'package:sing_box/sing_box.dart';

const orange = Color(0xFFFF6A00);
const graphite = Color(0xFF202329);
const panel = Color(0xFF30353D);
const muted = Color(0xFFADB4BE);

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();

  // Disable sing-box's persistent bbolt cache. On affected Android devices
  // its cache-file initialization can block core startup with
  // "initialize cache-file: timeout". This app does not require persistent
  // FakeIP / Clash / selected-outbound state to operate.
  // Set config options BEFORE initialize/connect so every generated config
  // uses the same safe settings.
  SingBox.instance.configOptions = const SingBoxConfigOptions(
    cacheFile: false,
    urlTestInterval: Duration(minutes: 3),
  );

  await SingBox.instance.initialize(const SingBoxOptions(
    android: SingBoxAndroidOptions(
      notificationTitle: 'Arena Route VPN',
      stopActionTitle: 'Отключить VPN',
      notificationIcon: 'ic_vpn',
    ),
  ));
  runApp(const ArenaRouteApp());
}

class ArenaRouteApp extends StatelessWidget {
  const ArenaRouteApp({super.key});
  @override
  Widget build(BuildContext context) => MaterialApp(
    debugShowCheckedModeBanner: false,
    title: 'Arena Route VPN',
    theme: ThemeData(
      brightness: Brightness.dark,
      scaffoldBackgroundColor: graphite,
      colorScheme: ColorScheme.fromSeed(seedColor: orange, brightness: Brightness.dark, primary: orange, surface: panel),
      appBarTheme: const AppBarTheme(backgroundColor: graphite, foregroundColor: Colors.white, elevation: 0),
      cardTheme: CardThemeData(color: panel, shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18))),
      inputDecorationTheme: InputDecorationTheme(
        filled: true, fillColor: panel,
        border: OutlineInputBorder(borderRadius: BorderRadius.circular(12), borderSide: BorderSide.none),
      ),
      useMaterial3: true,
    ),
    home: const HomeShell(),
  );
}

class RouteResult {
  RouteResult(this.name, this.ping, this.success, this.message, {
    this.profileId = '', this.server = '', this.port = 0, this.protocol = '',
    this.jitterMs = -1, this.lossPercent = -1, this.attempts = 1,
    this.failures = 0, this.checkedAt,
  });
  final String name;
  final int ping;
  final bool success;
  final String message;
  final String profileId;
  final String server;
  final int port;
  final String protocol;
  final int jitterMs;
  final double lossPercent;
  final int attempts;
  final int failures;
  final DateTime? checkedAt;
  String get endpoint => server.isEmpty ? 'адрес неизвестен' : '$server:$port';
  Map<String, dynamic> toMap() => {
    'name': name, 'ping': ping, 'success': success, 'message': message,
    'profileId': profileId, 'server': server, 'port': port, 'protocol': protocol,
    'jitterMs': jitterMs, 'lossPercent': lossPercent, 'attempts': attempts,
    'failures': failures, 'checkedAt': checkedAt?.toIso8601String(),
  };
  factory RouteResult.fromMap(Map<String, dynamic> m) => RouteResult(
    m['name'] as String? ?? 'Unknown',
    (m['ping'] as num?)?.toInt() ?? -1,
    m['success'] as bool? ?? false,
    m['message'] as String? ?? '',
    profileId: m['profileId'] as String? ?? '',
    server: m['server'] as String? ?? '',
    port: (m['port'] as num?)?.toInt() ?? 0,
    protocol: m['protocol'] as String? ?? '',
    jitterMs: (m['jitterMs'] as num?)?.toInt() ?? -1,
    lossPercent: (m['lossPercent'] as num?)?.toDouble() ?? -1,
    attempts: (m['attempts'] as num?)?.toInt() ?? 1,
    failures: (m['failures'] as num?)?.toInt() ?? 0,
    checkedAt: DateTime.tryParse(m['checkedAt'] as String? ?? ''),
  );
}

class HomeShell extends StatefulWidget {
  const HomeShell({super.key});
  @override
  State<HomeShell> createState() => _HomeShellState();
}

class _HomeShellState extends State<HomeShell> {
  final _secure = const FlutterSecureStorage();
  final _notifier = FlutterLocalNotificationsPlugin();
  final _subscriptionController = TextEditingController();
  StreamSubscription<SingBoxConnectionStatus>? _statusSub;
  StreamSubscription<SingBoxConnectionState>? _stateSub;
  StreamSubscription<SingBoxConnectionStats>? _statsSub;
  StreamSubscription<List<SingBoxOutboundGroup>>? _groupsSub;
  StreamSubscription<List<SingBoxConnection>>? _connectionsSub;
  StreamSubscription<SingBoxLogEntry>? _logsSub;
  Timer? _searchTimer;
  Timer? _diagnosticSaveTimer;
  int _tab = 0;
  bool _busy = false;
  bool _initialized = false;
  bool _searching = false;
  String _message = 'Готов к работе';
  SingBoxConnectionStatus _status = SingBoxConnectionStatus.disconnected;
  SingBoxConnectionStats? _stats;
  List<SingBoxServerConfig> _profiles = [];
  List<SingBoxServerConfig> _bestProfiles = [];
  List<SingBoxOutboundGroup> _groups = [];
  List<SingBoxConnection> _gameConnections = [];
  bool _notifiedRoute = false;
  bool _manualStop = false;
  DateTime? _lastGroupTestAt;
  List<RouteResult> _results = [];
  int _scanProgress = 0;
  int _scanTotal = 0;
  int _candidateCount = 24;
  final DateTime _sessionStartedAt = DateTime.now();
  final List<String> _sessionEvents = <String>[];
  final Map<String, int> _endpointHistory = <String, int>{};
  bool _diagnosticsLoaded = false;
  int _lastRunSucceeded = 0;
  int _lastRunFailed = 0;
  String _lastGameSignature = '';
  String? _pinnedProfileId;
  int? _pinnedBaselineGamePing;
  int? _pinnedImprovedGamePing;

  String _redact(String value) => value
      .replaceAll(RegExp(r'(private[_-]?key|public[_-]?key|password|token|client[_-]?id|secret|uuid|authorization|api[_-]?key|access[_-]?key|refresh[_-]?token|bearer)\s*[:=]\s*[^,\s]+', caseSensitive: false), r'$1=[REDACTED]')
      .replaceAll(RegExp(r'([a-zA-Z][a-zA-Z0-9+.-]*://)[^/@\s]+@', caseSensitive: false), r'$1[REDACTED]@')
      .replaceAll(RegExp(r'(https?://[^?\s]+)\?[^\s]+', caseSensitive: false), r'$1?[QUERY_REDACTED]');

  void _recordEvent(String message) {
    _sessionEvents.add('${DateTime.now().toIso8601String()}  ${_redact(message)}');
    if (_sessionEvents.length > 2000) _sessionEvents.removeRange(0, _sessionEvents.length - 2000);
    if (_diagnosticsLoaded) {
      _diagnosticSaveTimer?.cancel();
      _diagnosticSaveTimer = Timer(const Duration(seconds: 2), () => unawaited(_persistDiagnostics()));
    }
  }

  void _recordError(String stage, Object error, StackTrace stack) {
    final code = error is SingBoxException ? error.code.toString() : 'n/a';
    _recordEvent('ERROR stage=$stage type=${error.runtimeType} code=$code message=${_redact(error.toString())}');
    final lines = stack.toString().split('\n').take(16).join('\n');
    _recordEvent('STACK stage=$stage\n$lines');
  }

  Future<void> _loadDiagnostics() async {
    try {
      final events = await _secure.read(key: 'arena_route_events');
      if (events != null) {
        final decoded = jsonDecode(events) as List<dynamic>;
        _sessionEvents
          ..clear()
          ..addAll(decoded.whereType<String>().take(2000));
      }
      final history = await _secure.read(key: 'arena_route_endpoint_history');
      if (history != null) {
        final decoded = jsonDecode(history) as Map<String, dynamic>;
        _endpointHistory
          ..clear()
          ..addAll(decoded.map((k, v) => MapEntry(k, (v as num).toInt())));
      }
      final savedResults = await _secure.read(key: 'arena_route_results');
      if (savedResults != null) {
        final decoded = jsonDecode(savedResults) as List<dynamic>;
        _results = decoded.whereType<Map>().map((m) =>
          RouteResult.fromMap(Map<String, dynamic>.from(m))).toList();
      }
      final scanSummary = await _secure.read(key: 'arena_route_scan_summary');
      if (scanSummary != null) {
        final summary = jsonDecode(scanSummary) as Map<String, dynamic>;
        _scanProgress = (summary['scanProgress'] as num?)?.toInt() ?? 0;
        _scanTotal = (summary['scanTotal'] as num?)?.toInt() ?? 0;
        _lastRunSucceeded = (summary['lastRunSucceeded'] as num?)?.toInt() ?? 0;
        _lastRunFailed = (summary['lastRunFailed'] as num?)?.toInt() ?? 0;
        _candidateCount = ((summary['candidateCount'] as num?)?.toInt() ?? 24).clamp(1, 24).toInt();
      }
      _diagnosticsLoaded = true;
      _recordEvent('Persistent diagnostics restored: ${_results.length} route results, ${_endpointHistory.length} endpoint timestamps');
    } catch (e, st) {
      _diagnosticsLoaded = true;
      _recordError('diagnostics_restore', e, st);
    }
  }

  Future<void> _persistDiagnostics() async {
    try {
      await _secure.write(key: 'arena_route_events', value: jsonEncode(_sessionEvents));
      await _secure.write(key: 'arena_route_results', value: jsonEncode(_results.map((r) => r.toMap()).toList()));
      await _secure.write(key: 'arena_route_endpoint_history', value: jsonEncode(_endpointHistory));
      await _secure.write(key: 'arena_route_scan_summary', value: jsonEncode({
        'scanProgress': _scanProgress,
        'scanTotal': _scanTotal,
        'lastRunSucceeded': _lastRunSucceeded,
        'lastRunFailed': _lastRunFailed,
        'candidateCount': _candidateCount,
      }));
    } catch (_) {}
  }

  String _buildSessionReport() {
    final game = _gameConnections.map((c) => '- ${c.network.toUpperCase()} ${c.displayDestination}').join('\n');
    final routes = _results.map((r) =>
      '- ${r.name} | ${r.endpoint} | ${r.protocol} | ${r.success ? 'OK' : 'FAIL'} | RTT=${r.ping}ms | jitter=${r.jitterMs < 0 ? 'n/a' : r.jitterMs.toString() + 'ms'} | control-probe-failures=${r.failures}/${r.attempts} (${r.lossPercent < 0 ? 'n/a' : r.lossPercent.toStringAsFixed(1) + '%'}) | checked=${r.checkedAt?.toIso8601String() ?? 'n/a'} | ${r.message}').join('\n');
    return [
      'ARENA ROUTE VPN — TECHNICAL SESSION REPORT',
      'Generated: ${DateTime.now().toIso8601String()}',
      'Session started: ${_sessionStartedAt.toIso8601String()}',
      'VPN status: ${_status.name}',
      'Search active: $_searching',
      'Active route: $_activeRouteName',
      'Last message: $_message',
      'Library profiles: ${_profiles.length}',
      'Last scan: $_scanProgress / $_scanTotal | success=$_lastRunSucceeded | failed=$_lastRunFailed',
      'Traffic: download=${_stats?.downloadSpeed ?? 0} B/s, upload=${_stats?.uploadSpeed ?? 0} B/s',
      'GAME CONNECTIONS (${_gameConnections.length}):\n${game.isEmpty ? '(none currently detected)' : game}',
      'MATCH STATE: not inferred from process/network telemetry; no screen capture or match-state classifier is active.',
      'ROUTE PROBE RESULTS (${_results.length}):\n${routes.isEmpty ? '(none)' : routes}',
      'TECHNICAL EVENTS AND ERRORS:\n${_sessionEvents.isEmpty ? '(none recorded)' : _sessionEvents.join('\n')}',
      'IMPORTANT: RTT and failures are control-probe measurements, NOT Arena Breakout in-game ping or actual game UDP packet loss.',
      'WARP keys, credentials, subscription URLs and passwords are excluded.'
    ].join('\n');
  }

  @override
  void initState() {
    super.initState();
    _statusSub = SingBox.instance.watchConnectionStatus().listen((value) {
      if (_status != value) _recordEvent('VPN_STATUS ${value.name}');
      if (mounted) setState(() => _status = value);
    });
    _stateSub = SingBox.instance.watchConnectionState().listen((state) {
      final error = state.error;
      if (error != null) _recordEvent('VPN_RUNTIME_ERROR ${error.toString()}');
    }, onError: (Object e, StackTrace st) => _recordError('vpn_state_stream', e, st));
    _statsSub = SingBox.instance.watchConnectionStats().listen((value) {
      if (mounted) setState(() => _stats = value);
    });
    _groupsSub = SingBox.instance.watchGroups().listen(_handleGroups);
    _connectionsSub = SingBox.instance.watchConnections().listen((connections) {
      final game = connections.where((connection) =>
        connection.isActive && (connection.processName?.contains('com.proximabeta.mf.uamo') ?? false)).toList();
      final signature = game.map((c) => c.network + ':' + c.displayDestination).toList()..sort();
      final nextSignature = signature.join(',');
      if (nextSignature != _lastGameSignature) {
        _lastGameSignature = nextSignature;
        _recordEvent('GAME_NETWORK_STATE connections=${game.length} destinations=$nextSignature');
      }
      if (mounted) setState(() => _gameConnections = game);
    });
    _logsSub = SingBox.instance.watchLogs().listen((entry) {
      final level = entry.level.name.toLowerCase();
      if (level.contains('warn') || level.contains('error') || level.contains('fatal')) {
        _recordEvent('CORE_LOG level=$level ${entry.toString()}');
      }
    }, onError: (Object e, StackTrace st) => _recordError('core_log_stream', e, st));
    _recordEvent('APP_LAUNCHED');
    _searchTimer = Timer.periodic(const Duration(minutes: 10), (_) {
      // Background checks are allowed only while the user has an active VPN session.
      // Never start a tunnel or a route scan after the user has disconnected.
      if (!mounted || _busy || _manualStop || !_connected) return;
      _checkActiveRoute();
    });
    _load();
  }

  Future<void> _load() async {
    try {
      await _notifier.initialize(const InitializationSettings(android: AndroidInitializationSettings('@mipmap/ic_launcher')));
      await _notifier.resolvePlatformSpecificImplementation<AndroidFlutterLocalNotificationsPlugin>()?.requestNotificationsPermission();
      await SingBox.instance.requestNotificationPermission();
      await SingBox.instance.saveSettings(const SingBoxSettings(autoConnectOnStart: false, startOnBoot: false, allowBypass: false));
      // Only the app's small control-plane requests bypass the tunnel so it can discover a replacement when all VPN nodes fail.
      await SingBox.instance.addAppToBypass('com.arena.routevpn');
      _profiles = await SingBox.instance.getServerConfigs();
      _pinnedProfileId = await _secure.read(key: 'arena_pinned_profile_id');
      _pinnedBaselineGamePing = int.tryParse(await _secure.read(key: 'arena_pinned_baseline_ping') ?? '');
      _pinnedImprovedGamePing = int.tryParse(await _secure.read(key: 'arena_pinned_improved_ping') ?? '');
      if (_pinnedProfileId != null && !_profiles.any((p) => p.id == _pinnedProfileId)) {
        _recordEvent('PINNED_PROFILE_MISSING id=$_pinnedProfileId');
        _pinnedProfileId = null;
        await _secure.delete(key: 'arena_pinned_profile_id');
      }
      await _loadDiagnostics();
      if (mounted) { setState(() { _initialized = true; _message = _profiles.isEmpty ? 'Библиотека пуста — нажми кнопку поиска' : 'Библиотека: ${_profiles.length} туннелей'; }); }
      // Do not silently establish a VPN tunnel during app startup.
      // The user controls connection exclusively with the main power button.
    } catch (e, st) {
      _recordError('app_initialization', e, st);
      if (mounted) setState(() { _initialized = true; _message = 'Ошибка запуска: $e'; });
    }
  }

  @override
  void dispose() {
    _statusSub?.cancel();
    _stateSub?.cancel();
    _statsSub?.cancel();
    _groupsSub?.cancel();
    _connectionsSub?.cancel();
    _logsSub?.cancel();
    _subscriptionController.dispose();
    _searchTimer?.cancel();
    _diagnosticSaveTimer?.cancel();
    super.dispose();
  }

  void _handleGroups(List<SingBoxOutboundGroup> groups) {
    if (!mounted) return;
    // Late native group updates must never restart the search UI after a manual stop.
    if (_manualStop) {
      setState(() => _groups = groups);
      return;
    }
    final group = _firstOrNull(groups.where((g) => g.items.isNotEmpty));
    if (group == null) {
      setState(() => _groups = groups);
      return;
    }
    final working = group.items.where((item) => item.urlTestDelay != null && item.urlTestDelay! > 0).toList();
    final selected = _firstOrNull(group.items.where((item) => item.tag == group.selected));
    final updatedResults = List<RouteResult>.from(_results);
    for (final item in group.items) {
      final profile = _firstOrNull(_profiles.where((p) => p.name == item.tag));
      final index = updatedResults.indexWhere((r) => r.name == item.tag);
      final previous = index >= 0 ? updatedResults[index] : null;
      final delay = item.urlTestDelay ?? previous?.ping ?? -1;
      final updated = RouteResult(
        item.tag, delay, item.urlTestDelay != null && item.urlTestDelay! > 0,
        previous?.message ?? '',
        profileId: previous?.profileId ?? profile?.id ?? '',
        server: previous?.server ?? profile?.server ?? '',
        port: previous?.port ?? profile?.port ?? 0,
        protocol: previous?.protocol ?? profile?.protocol ?? '',
        jitterMs: previous?.jitterMs ?? -1,
        lossPercent: previous?.lossPercent ?? -1,
        attempts: previous?.attempts ?? 1,
        failures: previous?.failures ?? 0,
        checkedAt: previous?.checkedAt,
      );
      if (index >= 0) {
        updatedResults[index] = updated;
      } else {
        updatedResults.add(updated);
      }
    }
    if (working.isNotEmpty) {
      setState(() {
        _groups = groups;
        _results = updatedResults;
        unawaited(_persistDiagnostics());
        _searching = false;
        _message = 'Рабочий маршрут: ${selected?.tag ?? group.selected} • ${selected?.urlTestDelay ?? working.first.urlTestDelay} ms';
      });
      if (!_notifiedRoute) {
        _notifiedRoute = true;
        _notifier.show(4102, 'Arena Route VPN', 'Найден рабочий туннель: ${selected?.tag ?? group.selected}',
          const NotificationDetails(android: AndroidNotificationDetails(
            'arena_route_found', 'Найденные туннели',
            channelDescription: 'Уведомления о найденных и проверенных маршрутах',
            importance: Importance.high, priority: Priority.high,
          )));
      }
    } else {
      setState(() {
        _groups = groups;
        _results = updatedResults;
        unawaited(_persistDiagnostics());
        _searching = true;
        _message = 'Проверяем доступные туннели Cloudflare…';
      });
    }
  }

  bool get _connected => _status == SingBoxConnectionStatus.connected;
  String get _activeRouteName {
    final group = _firstOrNull(_groups.where((g) => g.items.isNotEmpty));
    return group?.selected ?? 'AUTO';
  }

  Future<void> _toggleVpn() async {
    if (_busy && !_searching) return;
    // A second press always means STOP, including while route discovery is running.
    if (_connected || _searching ||
        _status == SingBoxConnectionStatus.connecting ||
        _status == SingBoxConnectionStatus.disconnecting) {
      _manualStop = true;
      _notifiedRoute = false;
      _recordEvent('VPN_DISCONNECT_REQUEST user_action=true');
      setState(() { _busy = true; _searching = false; _message = 'Отключаем VPN…'; });
      try {
        await SingBox.instance.disconnect();
        if (mounted) setState(() => _message = 'VPN отключён');
      } catch (e) {
        _recordError('vpn_disconnect', e, StackTrace.current);
        if (mounted) setState(() => _message = 'Ошибка отключения: $e');
      } finally {
        if (mounted) setState(() => _busy = false);
      }
      return;
    }

    _manualStop = false;
    _recordEvent('VPN_CONNECT_BUTTON_PRESSED');
    setState(() { _busy = true; _message = 'Подключаем VPN…'; });
    try {
      _profiles = await SingBox.instance.getServerConfigs();
      final pinned = _pinnedProfileId == null ? null : _firstOrNull(_profiles.where((p) => p.id == _pinnedProfileId));
      if (pinned != null) {
        _recordEvent('VPN_CONNECT_PINNED profile=${pinned.name} id=${pinned.id}');
        await SingBox.instance.connectToServers([pinned]);
        if (mounted) setState(() => _message = 'Подключено через закреплённый маршрут: ${pinned.name}');
      } else if (_bestProfiles.isEmpty) {
        final profileById = {for (final p in _profiles) p.id: p};
        final freshCutoff = DateTime.now().subtract(const Duration(hours: 24));
        _bestProfiles = _results.where((r) =>
            r.success && r.profileId.isNotEmpty && r.checkedAt != null && r.checkedAt!.isAfter(freshCutoff))
            .take(16).map((r) => profileById[r.profileId])
            .whereType<SingBoxServerConfig>().toList();
      }
      if (_bestProfiles.isEmpty) {
        unawaited(_startSearch(connectAfterSearch: true));
      } else {
        _recordEvent('VPN_CONNECT_REQUEST verified_profiles=${_bestProfiles.length}');
        await SingBox.instance.connectToServers(_bestProfiles);
        if (mounted) setState(() => _message = 'VPN подключён через проверенные маршруты');
      }
    } catch (e) {
      _recordError('vpn_connect', e, StackTrace.current);
      if (mounted) setState(() => _message = 'Не удалось подключиться: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _checkActiveRoute() async {
    // Never run URL-test selection while Arena Breakout has active connections:
    // a selector update can change the outbound and interrupt an ongoing match.
    if (_gameConnections.isNotEmpty) {
      if (mounted && !_searching) {
        setState(() => _message = 'Матч идёт: текущий маршрут закреплён, проверку переключения отложили');
      }
      return;
    }
    if (_searching) {
      await _refreshGroups();
      return;
    }
    await _refreshGroups();
  }

  Future<void> _refreshGroups({bool force = false}) async {
    final now = DateTime.now();
    if (!force && _lastGroupTestAt != null && now.difference(_lastGroupTestAt!) < const Duration(minutes: 30)) return;
    _lastGroupTestAt = now;
    final groups = _groups.where((g) => g.items.isNotEmpty).toList();
    if (groups.isEmpty) {
      await _startSearch(force: true);
      return;
    }
    for (final group in groups) {
      await SingBox.instance.urlTest(group.tag);
    }
  }

  Future<void> _startSearch({bool force = false, bool connectAfterSearch = false}) async {
    if (_searching && !force) return;
    if (_gameConnections.isNotEmpty) {
      if (mounted) setState(() => _message = 'Расширение библиотеки маршрутов применим после завершения игрового трафика');
      return;
    }
    _manualStop = false;
    _recordEvent('SEARCH_REQUESTED candidatesPerRun=$_candidateCount');
    setState(() { _searching = true; _scanProgress = 0; _scanTotal = 0; _bestProfiles = []; _message = 'Отключаем VPN перед безопасной проверкой…'; });
    try {
      // Candidate probing must happen with the Android VPN stopped. sing_box
      // starts a temporary no-TUN core for pingServers() in this state.
      if (_status != SingBoxConnectionStatus.disconnected) {
        await SingBox.instance.disconnect();
      }
      if (_manualStop) return;
      await _registerWarpAndScan();
    } catch (e, st) {
      // WARP is optional. If its registration/API is unavailable, still scan
      // every provider profile already in the user's library.
      _recordError('warp_source_unavailable', e, st);
      if (!_manualStop) {
        _profiles = await SingBox.instance.getServerConfigs();
        if (_profiles.isNotEmpty) {
          _recordEvent('SEARCH_FALLBACK imported_profiles=${_profiles.length} reason=warp_source_unavailable');
          if (mounted) setState(() { _searching = false; _message = 'Источник WARP недоступен. Проверяем остальные добавленные источники…'; });
          await _scanLibrary();
        } else if (mounted) {
          setState(() => _message = 'WARP недоступен, а других источников пока нет. Добавь подписку узлов. Ошибка: $e');
        }
      }
    }
    if (connectAfterSearch && !_manualStop) {
      if (_bestProfiles.isNotEmpty) {
        _recordEvent('AUTO_CONNECT_AFTER_SEARCH candidates=${_bestProfiles.length}');
        await _connectBest();
      } else if (mounted) {
        setState(() => _message = 'Проверка завершена: рабочих узлов нет. VPN не подключён.');
      }
    }
    } finally {
      // A scan operation may finish after the first disconnect request. Stop once
      // more here so a late connectToServers completion cannot leave the VPN alive.
      if (_manualStop) {
        try {
          await SingBox.instance.disconnect();
          _recordEvent('Manual stop confirmed after scan cancellation');
        } catch (e) {
          _recordEvent('Disconnect after scan cancellation failed: $e');
        }
      }
      if (mounted) setState(() => _searching = false);
    }
  }


  Future<void> _registerWarpAndScan() async {
    String privateKey;
    String clientId;
    String endpoint;
    String v4;
    String v6;
    String peerKey;
    final cached = await _secure.read(key: 'warp_account');
    if (cached != null) {
      final account = jsonDecode(cached) as Map<String, dynamic>;
      privateKey = account['privateKey'] as String;
      clientId = account['clientId'] as String;
      endpoint = account['endpoint'] as String;
      v4 = account['v4'] as String;
      v6 = account['v6'] as String;
      peerKey = account['peerKey'] as String;
    } else {
      final algorithm = X25519();
      final keyPair = await algorithm.newKeyPair();
      privateKey = base64Encode(await keyPair.extractPrivateKeyBytes());
      final publicKey = base64Encode((await keyPair.extractPublicKey()).bytes);
      final requestBody = jsonEncode({
        'key': publicKey, 'install_id': '', 'fcm_token': '',
        'tos': DateTime.now().toUtc().toIso8601String(),
        'model': 'PC', 'type': 'Android', 'locale': 'en_US',
      });
      http.Response? response;
      for (final apiHost in ['https://api.devices.cloudflare.com', 'https://api.cloudflareclient.com']) {
        try {
          final r = await http.post(Uri.parse('$apiHost/v0a2158/reg'),
            headers: const {
              'Content-Type': 'application/json',
              'User-Agent': 'okhttp/3.12.1',
              'CF-Client-Version': 'a-7.21-0721',
            },
            body: requestBody).timeout(const Duration(seconds: 8));
          if (r.statusCode == 200) { response = r; break; }
        } catch (_) {}
      }
      if (response == null) throw Exception('Cloudflare WARP API недоступен');
      final responseJson = jsonDecode(response.body) as Map<String, dynamic>;
      final config = responseJson['config'] as Map<String, dynamic>;
      final peer = (config['peers'] as List).first as Map<String, dynamic>;
      final iface = config['interface'] as Map<String, dynamic>;
      final addresses = iface['addresses'] as Map<String, dynamic>;
      clientId = config['client_id'] as String;
      endpoint = (peer['endpoint'] as Map<String, dynamic>)['host'] as String;
      v4 = _cidr(addresses['v4'] as String, 32);
      v6 = _cidr(addresses['v6'] as String? ?? '', 128);
      peerKey = peer['public_key'] as String;
      final reservedCheck = base64Decode(base64.normalize(clientId));
      if (reservedCheck.length != 3) throw Exception('Некорректный WARP client_id');
      await _secure.write(key: 'warp_account', value: jsonEncode({
        'privateKey': privateKey,
        'clientId': clientId,
        'endpoint': endpoint,
        'v4': v4,
        'v6': v6,
        'peerKey': peerKey,
        'createdAt': DateTime.now().toUtc().toIso8601String(),
      }));
    }
    // Cloudflare responses and secure-storage values may contain folded whitespace or
    // URL-safe Base64. Canonicalize before passing keys into the WireGuard URI parser.
    String cleanBase64(String value) => value
        .replaceAll(RegExp(r'\s+'), '')
        .replaceAll('-', '+')
        .replaceAll('_', '/');
    privateKey = cleanBase64(privateKey);
    peerKey = cleanBase64(peerKey);
    clientId = cleanBase64(clientId);
    try {
      if (base64Decode(base64.normalize(privateKey)).length != 32 ||
          base64Decode(base64.normalize(peerKey)).length != 32) {
        throw const FormatException('WireGuard key must decode to 32 bytes');
      }
    } on FormatException {
      throw Exception('Некорректный ключ WARP в сохранённой конфигурации. Пересоздайте WARP-профиль.');
    }
    final reserved = base64Decode(base64.normalize(clientId));
    if (reserved.length != 3) throw Exception('Некорректный WARP client_id');
    final split = endpoint.lastIndexOf(':');
    final host = split > 0 ? endpoint.substring(0, split) : endpoint;
    final port = split > 0 ? int.tryParse(endpoint.substring(split + 1)) ?? 2408 : 2408;

    if (_manualStop) return;
    final candidates = await _candidateEndpoints(bootstrapHost: host);
    final selectedEndpoints = <String>[];
    final defaultEndpoint = '$host:$port';
    selectedEndpoints.add(defaultEndpoint);
    selectedEndpoints.addAll(candidates.where((value) => value != defaultEndpoint).take(_candidateCount - 1));
    _recordEvent('SEARCH_CANDIDATES_SELECTED count=${selectedEndpoints.length} freshOrOldestFirst=true pool=curated_ranges_plus_dns');

    final existing = await SingBox.instance.getServerConfigs();
    final existingWarpByEndpoint = <String, SingBoxServerConfig>{
      for (final profile in existing.where((p) => p.name.startsWith('WARP-')))
        '${profile.server}:${profile.port}': profile,
    };
    final linksToImport = <String>[];
    for (var i = 0; i < selectedEndpoints.length; i++) {
      final value = selectedEndpoints[i];
      final splitAt = value.lastIndexOf(':');
      final candidateHost = value.substring(0, splitAt);
      final candidatePort = int.parse(value.substring(splitAt + 1));
      final name = i == 0 ? 'WARP-default' : 'WARP-${i.toString().padLeft(3, '0')}';
      if (!existingWarpByEndpoint.containsKey(value)) {
        linksToImport.add(_warpLink(privateKey, candidateHost, candidatePort, peerKey, v4, v6, reserved, name));
      }
    }
    _recordEvent('SEARCH_IMPORT new_profiles=${linksToImport.length} reused_profiles=${selectedEndpoints.length - linksToImport.length}');
    if (mounted) setState(() {
      _message = 'Подготовлено ${selectedEndpoints.length} уникальных адресов. Новых профилей: ${linksToImport.length}';
      _scanProgress = 0;
      _scanTotal = selectedEndpoints.length;
      _lastRunSucceeded = 0;
      _lastRunFailed = 0;
    });
    if (_manualStop) return;
    if (linksToImport.isNotEmpty) {
      await SingBox.instance.importServerConfigs(linksToImport.join('\n'));
    }
    if (_manualStop) return;
    _profiles = await SingBox.instance.getServerConfigs();

    final profilesByEndpoint = <String, SingBoxServerConfig>{
      for (final profile in _profiles.where((p) => p.name.startsWith('WARP-')))
        '${profile.server}:${profile.port}': profile,
    };
    final warpProfiles = <SingBoxServerConfig>[];
    for (final value in selectedEndpoints) {
      final profile = profilesByEndpoint[value] ?? existingWarpByEndpoint[value];
      if (profile != null) warpProfiles.add(profile);
    }
    // WARP is one discovery source, not the whole route library. Include every
    // imported provider/profile so the optimizer compares different protocols
    // and operators in the same safe, no-TUN probe pass.
    final scanById = <String, SingBoxServerConfig>{};
    // Previously discovered WARP endpoints must not be re-probed as part of
    // every run. Keep imported non-WARP provider profiles, then add only the
    // small, explicitly selected WARP candidate batch for this run.
    for (final profile in _profiles.where((p) => !p.name.startsWith('WARP-'))) {
      scanById[profile.id] = profile;
    }
    for (final profile in warpProfiles) {
      scanById[profile.id] = profile;
    }
    final scanProfiles = scanById.values.toList();
    if (scanProfiles.isEmpty) throw Exception('Нет профилей для проверки');
    if (mounted) setState(() {
      _scanTotal = scanProfiles.length;
      _message = 'Проверяем ${scanProfiles.length} узлов из всех добавленных источников без включения системного VPN…';
    });
    _recordEvent('SEARCH_STARTED total=${scanProfiles.length} warp_candidates=${warpProfiles.length} imported_profiles=${_profiles.length} concurrency=4 batch=16 tunnel=OFF');
    final byId = {for (final p in scanProfiles) p.id: p};
    final successful = <SingBoxServerConfig>[];
    var persistedSinceLast = 0;
    for (var start = 0; start < scanProfiles.length; start += 16) {
      if (_manualStop) { await SingBox.instance.disconnect(); return; }
      final batch = scanProfiles.skip(start).take(16).toList();
      await for (final result in SingBox.instance.pingServers(
        batch, concurrency: 4, timeout: const Duration(seconds: 5),
      )) {
        if (_manualStop) break;
        final profile = byId[result.serverId];
        if (profile == null) continue;
        final endpointKey = '${profile.server}:${profile.port}';
        _endpointHistory[endpointKey] = DateTime.now().millisecondsSinceEpoch;
        if (result.success) {
          successful.add(profile);
          _recordEvent('PROBE_OK endpoint=$endpointKey protocol=${profile.protocol} rtt=${result.ping}ms method=${result.method.name} url=${result.url}');
        } else {
          _recordEvent('PROBE_FAIL endpoint=$endpointKey protocol=${profile.protocol} error=${result.errorMessage ?? 'no response'}');
        }
        if (mounted) setState(() {
          _scanProgress++;
          final newResult = RouteResult(
            profile.name, result.ping, result.success,
            result.errorMessage ?? (result.success ? '' : 'Нет ответа от контрольного узла'),
            profileId: profile.id, server: profile.server, port: profile.port,
            protocol: profile.protocol, attempts: 1, failures: result.success ? 0 : 1,
            lossPercent: result.success ? 0 : 100,
            checkedAt: DateTime.now(),
          );
          final oldIndex = _results.indexWhere((r) => r.profileId == profile.id);
          if (oldIndex >= 0) {
            _results[oldIndex] = newResult;
          } else {
            _results.add(newResult);
          }
          _results.sort((x, y) {
            if (x.success != y.success) return x.success ? -1 : 1;
            return x.ping.compareTo(y.ping);
          });
        });
        persistedSinceLast++;
        if (persistedSinceLast >= 10) {
          persistedSinceLast = 0;
          await _persistDiagnostics();
        }
      }
    }
    if (_manualStop) { await SingBox.instance.disconnect(); return; }
    _lastRunSucceeded = successful.length;
    _lastRunFailed = scanProfiles.length - successful.length;
    await _persistDiagnostics();
    if (successful.isEmpty) {
      _recordEvent('SEARCH_COMPLETED checked=$_scanProgress success=0 failed=$_lastRunFailed');
      if (mounted) setState(() {
        _searching = false;
        _bestProfiles = [];
        _message = 'Рабочих узлов не найдено. VPN выключен, обычный интернет не затронут.';
      });
      return;
    }

    successful.sort((x, y) {
      final px = _results.firstWhere((r) => r.profileId == x.id).ping;
      final py = _results.firstWhere((r) => r.profileId == y.id).ping;
      return px.compareTo(py);
    });
    final finalists = successful.take(16).toList();
    final samples = <String, List<int>>{for (final p in finalists) p.id: <int>[]};
    _recordEvent('FINALISTS_RECHECK count=${finalists.length} rounds=5');
    for (var round = 0; round < 5; round++) {
      if (_manualStop) { await SingBox.instance.disconnect(); return; }
      await for (final result in SingBox.instance.pingServers(
        finalists, concurrency: 2, timeout: const Duration(seconds: 6),
      )) {
        if (_manualStop) break;
        if (result.success) samples[result.serverId]?.add(result.ping);
      }
    }
    if (_manualStop) { await SingBox.instance.disconnect(); return; }
    for (final profile in finalists) {
      final values = samples[profile.id] ?? <int>[];
      final average = values.isEmpty ? -1 : (values.reduce((x, y) => x + y) / values.length).round();
      final jitter = _averageJitter(values);
      final failures = 5 - values.length;
      final loss = failures * 20.0;
      final oldIndex = _results.indexWhere((r) => r.profileId == profile.id);
      if (oldIndex >= 0) {
        _results[oldIndex] = RouteResult(
          profile.name, average, values.length >= 3,
          values.length >= 3 ? '' : 'Повторная проверка нестабильна',
          profileId: profile.id, server: profile.server, port: profile.port,
          protocol: profile.protocol, jitterMs: jitter, lossPercent: loss,
          attempts: 5, failures: failures, checkedAt: DateTime.now(),
        );
        _recordEvent('FINALIST_RESULT endpoint=${profile.server}:${profile.port} replies=${values.length}/5 avg=${average}ms jitter=${jitter}ms control_probe_failures=$failures/5');
      }
    }
    _results.sort((x, y) {
      if (x.success != y.success) return x.success ? -1 : 1;
      if (x.lossPercent != y.lossPercent) return x.lossPercent.compareTo(y.lossPercent);
      if (x.ping != y.ping) return x.ping.compareTo(y.ping);
      return x.jitterMs.compareTo(y.jitterMs);
    });
    if (_results.length > 3000) {
      _results.sort((x, y) =>
        (y.checkedAt?.millisecondsSinceEpoch ?? 0).compareTo(x.checkedAt?.millisecondsSinceEpoch ?? 0));
      _results.removeRange(3000, _results.length);
    }
    _profiles = await SingBox.instance.getServerConfigs();
    final profileById = {for (final p in _profiles) p.id: p};
    final finalistIds = finalists.map((p) => p.id).toSet();
    _bestProfiles = _results.where((r) =>
        finalistIds.contains(r.profileId) && r.success && r.profileId.isNotEmpty)
        .take(16).map((r) => profileById[r.profileId])
        .whereType<SingBoxServerConfig>().toList();
    _recordEvent('SEARCH_COMPLETED checked=$_scanProgress success=$_lastRunSucceeded failed=$_lastRunFailed finalists=${_bestProfiles.length} sources=all_imported_profiles_plus_warp');
    await _persistDiagnostics();
    if (mounted) setState(() => _message = 'Проверка завершена. Отобрано ${_bestProfiles.length} стабильных маршрутов.');
  }

  int _averageJitter(List<int> values) {
    if (values.length < 2) return -1;
    var total = 0;
    for (var i = 1; i < values.length; i++) { total += (values[i] - values[i - 1]).abs(); }
    return (total / (values.length - 1)).round();
  }

  String _cidr(String value, int bits) {
    if (value.isEmpty) return '';
    return value.contains('/') ? value : '$value/$bits';
  }

  String _warpLink(String priv, String host, int port, String peer, String v4, String v6, List<int> reserved, String name) {
    final addresses = [v4, if (v6.isNotEmpty) v6].join(',');
    final params = <String, String>{
      'publickey': peer,
      'address': addresses,
      'allowedips': '0.0.0.0/0,::/0',
      'mtu': '1280',
      'reserved': reserved.join(','),
      'keepalive': '25',
    };
    final query = params.entries.map((entry) =>
      '${Uri.encodeQueryComponent(entry.key)}=${Uri.encodeQueryComponent(entry.value)}'
    ).join('&');
    return 'wireguard://${Uri.encodeComponent(priv)}@$host:$port?$query#${Uri.encodeComponent(name)}';
  }

  Future<List<String>> _candidateEndpoints({String? bootstrapHost}) async {
    const cidrs = [
      '162.159.192', '162.159.193', '162.159.195', '188.114.96',
      '188.114.97', '188.114.98', '188.114.99', '8.6.112',
      '8.34.70', '8.34.146', '8.35.211', '8.39.125',
      '8.39.204', '8.39.214', '8.47.69',
    ];
    const ports = [2408, 500, 1701, 4500, 854, 859, 864, 878, 880, 890, 891, 894, 903];
    final endpoints = <String>{};
    if (bootstrapHost != null && InternetAddress.tryParse(bootstrapHost) == null) {
      try {
        final resolved = await InternetAddress.lookup(bootstrapHost)
            .timeout(const Duration(seconds: 5));
        for (final address in resolved) {
          for (final port in ports) {
            endpoints.add('${address.address}:$port');
          }
        }
        _recordEvent('DNS_DISCOVERY host=$bootstrapHost addresses=${resolved.map((a) => a.address).join(',')}');
      } catch (e, st) {
        _recordError('endpoint_dns_discovery', e, st);
      }
    }
    // Walk the full host space of curated Cloudflare prefixes, not five
    // repeated sample addresses. History rotation chooses never-tested nodes first.
    for (final base in cidrs) {
      for (var hostOctet = 1; hostOctet <= 254; hostOctet++) {
        for (final port in ports) {
          endpoints.add('$base.$hostOctet:$port');
        }
      }
    }
    final ordered = endpoints.toList()
      ..sort((x, y) => (_endpointHistory[x] ?? 0).compareTo(_endpointHistory[y] ?? 0));
    final chosen = ordered.take(_candidateCount).toList();
    _recordEvent('ENDPOINT_POOL total=${ordered.length} never_or_oldest_first=${chosen.length}');
    return chosen;
  }
  Future<void> _addSubscription() async {
    final url = _subscriptionController.text.trim();
    if (url.isEmpty) return;
    setState(() { _busy = true; _message = 'Загружаем список серверов…'; });
    _recordEvent('SUBSCRIPTION_IMPORT_STARTED');
    try {
      final sub = await SingBox.instance.addSubscription(url, name: 'Публичный источник');
      _profiles = await SingBox.instance.getServerConfigs();
      _recordEvent('SUBSCRIPTION_IMPORT_COMPLETED servers=${sub.serverCount} library=${_profiles.length}');
      if (mounted) setState(() => _message = 'Добавлено серверов: ${sub.serverCount}. Они сохранены, но не подключены автоматически.');
      _subscriptionController.clear();
    } catch (e, st) {
      _recordError('subscription_import', e, st);
      if (mounted) setState(() => _message = 'Не удалось загрузить источник: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _scanLibrary() async {
    if (_gameConnections.isNotEmpty) {
      _snack('Проверку отложили до выхода из игры, чтобы не менять маршрут в матче');
      return;
    }
    if (_searching || _busy) return;
    _profiles = await SingBox.instance.getServerConfigs();
    if (_profiles.isEmpty) { await _startSearch(); return; }
    _manualStop = false;
    setState(() {
      _busy = true;
      _searching = true;
      _scanProgress = 0;
      _scanTotal = _profiles.length;
      _results.removeWhere((r) => r.profileId.isNotEmpty && !_profiles.any((p) => p.id == r.profileId));
      _lastRunSucceeded = 0;
      _lastRunFailed = 0;
      _message = 'Отключаем VPN и проверяем библиотеку без перехвата трафика…';
    });
    _recordEvent('LIBRARY_SCAN_STARTED profiles=${_profiles.length}');
    try {
      final status = await SingBox.instance.getConnectionStatus();
      if (status != SingBoxConnectionStatus.disconnected) {
        await SingBox.instance.disconnect();
        _recordEvent('VPN_DISCONNECTED_FOR_LIBRARY_SCAN');
      }
      final byId = {for (final p in _profiles) p.id: p};
      for (var start = 0; start < _profiles.length; start += 16) {
        if (_manualStop) break;
        final batch = _profiles.skip(start).take(16).toList();
        await for (final result in SingBox.instance.pingServers(
          batch, concurrency: 2, timeout: const Duration(seconds: 5),
        )) {
          if (_manualStop) break;
          final profile = byId[result.serverId];
          if (profile == null) continue;
          final newResult = RouteResult(
            profile.name, result.ping, result.success,
            result.errorMessage ?? (result.success ? '' : 'Нет ответа'),
            profileId: profile.id, server: profile.server, port: profile.port,
            protocol: profile.protocol, attempts: 1, failures: result.success ? 0 : 1,
            lossPercent: result.success ? 0 : 100, checkedAt: DateTime.now(),
          );
          final oldIndex = _results.indexWhere((r) => r.profileId == profile.id);
          if (oldIndex >= 0) {
            _results[oldIndex] = newResult;
          } else {
            _results.add(newResult);
          }
          _endpointHistory['${profile.server}:${profile.port}'] = DateTime.now().millisecondsSinceEpoch;
          _scanProgress++;
          _recordEvent('${result.success ? 'LIBRARY_PROBE_OK' : 'LIBRARY_PROBE_FAIL'} profile=${profile.name} endpoint=${profile.server}:${profile.port} rtt=${result.ping} error=${result.errorMessage ?? ''}');
          if (mounted) setState(() {});
          if (_scanProgress % 10 == 0) await _persistDiagnostics();
        }
      }
      if (!_manualStop) {
        _results.sort((x, y) {
          if (x.success != y.success) return x.success ? -1 : 1;
          return x.ping.compareTo(y.ping);
        });
        _lastRunSucceeded = _results.where((r) => r.success).length;
        _lastRunFailed = _results.length - _lastRunSucceeded;
        final profileById = {for (final p in _profiles) p.id: p};
        _bestProfiles = _results.where((r) => r.success).take(16)
            .map((r) => profileById[r.profileId])
            .whereType<SingBoxServerConfig>().toList();
        _recordEvent('LIBRARY_SCAN_COMPLETED checked=$_scanProgress success=$_lastRunSucceeded failed=$_lastRunFailed');
        if (mounted) setState(() => _message = 'Проверка завершена: $_lastRunSucceeded ответили, $_lastRunFailed без ответа. VPN выключен.');
      } else {
        _recordEvent('LIBRARY_SCAN_CANCELLED checked=$_scanProgress');
        if (mounted) setState(() => _message = 'Проверка остановлена пользователем.');
      }
      await _persistDiagnostics();
    } catch (e, st) {
      _recordError('library_scan', e, st);
      if (mounted) setState(() => _message = 'Ошибка проверки библиотеки: $e');
    } finally {
      if (_manualStop) {
        try { await SingBox.instance.disconnect(); } catch (_) {}
      }
      if (mounted) setState(() { _busy = false; _searching = false; });
    }
  }

  Future<void> _pinRoute(RouteResult route) async {
    final profile = _firstOrNull(_profiles.where((p) => p.id == route.profileId));
    if (profile == null || !route.success) {
      _snack('Закрепить можно только существующий профиль с успешной контрольной проверкой');
      return;
    }
    if (_gameConnections.isNotEmpty && _pinnedProfileId != profile.id) {
      _snack('Сначала заверши игровую сессию. Активный маршрут не переключаем во время игры.');
      return;
    }
    final before = TextEditingController();
    final after = TextEditingController();
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('Подтвердить улучшение в игре'),
        content: Column(mainAxisSize: MainAxisSize.min, children: [
          const Text('Введи игровой ping ДО и ПОСЛЕ переключения. Закрепление разрешено только если новый результат лучше. Это ручная фиксация твоих игровых замеров, не контрольный ping узла.'),
          const SizedBox(height: 12),
          TextField(controller: before, keyboardType: TextInputType.number, decoration: const InputDecoration(labelText: 'Было, мс')),
          const SizedBox(height: 8),
          TextField(controller: after, keyboardType: TextInputType.number, decoration: const InputDecoration(labelText: 'Стало, мс')),
        ]),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialogContext, false), child: const Text('ОТМЕНА')),
          FilledButton(onPressed: () {
            final a = int.tryParse(before.text.trim());
            final b = int.tryParse(after.text.trim());
            if (a == null || b == null || a <= 0 || b <= 0 || b >= a) {
              ScaffoldMessenger.of(dialogContext).showSnackBar(const SnackBar(content: Text('Нужно указать два значения, и «стало» должно быть меньше «было».')));
              return;
            }
            Navigator.pop(dialogContext, true);
          }, child: const Text('ЗАКРЕПИТЬ')),
        ],
      ),
    );
    if (confirmed != true) { before.dispose(); after.dispose(); return; }
    final baseline = int.parse(before.text.trim());
    final improved = int.parse(after.text.trim());
    before.dispose();
    after.dispose();
    _pinnedProfileId = profile.id;
    _pinnedBaselineGamePing = baseline;
    _pinnedImprovedGamePing = improved;
    await _secure.write(key: 'arena_pinned_profile_id', value: profile.id);
    await _secure.write(key: 'arena_pinned_baseline_ping', value: '$baseline');
    await _secure.write(key: 'arena_pinned_improved_ping', value: '$improved');
    _recordEvent('ROUTE_PINNED_MANUAL name=${profile.name} endpoint=${profile.server}:${profile.port} game_ping_before=${baseline}ms game_ping_after=${improved}ms control_probe_rtt=${route.ping}ms');
    await _persistDiagnostics();
    if (mounted) setState(() => _message = 'Закреплён ${profile.name}: игровой ping ${baseline} → ${improved} мс. Автопоиск не заменит его.');
    _snack('Улучшенный маршрут закреплён.');
  }

  Future<void> _unpinRoute() async {
    final oldId = _pinnedProfileId;
    _pinnedProfileId = null;
    await _secure.delete(key: 'arena_pinned_profile_id');
    await _secure.delete(key: 'arena_pinned_baseline_ping');
    await _secure.delete(key: 'arena_pinned_improved_ping');
    _pinnedBaselineGamePing = null;
    _pinnedImprovedGamePing = null;
    _recordEvent('ROUTE_UNPINNED id=${oldId ?? 'none'}');
    await _persistDiagnostics();
    if (mounted) setState(() => _message = 'Закрепление снято. Автоматический выбор снова разрешён.');
  }

  Future<void> _connectBest() async {
    if (_gameConnections.isNotEmpty) {
      _snack('Маршрут не меняем во время игрового трафика');
      return;
    }
    _profiles = await SingBox.instance.getServerConfigs();
    final profileById = {for (final p in _profiles) p.id: p};
    final freshCutoff = DateTime.now().subtract(const Duration(hours: 24));
    final cachedBest = _bestProfiles.where((p) => profileById.containsKey(p.id))
        .map((p) => profileById[p.id]!).toList();
    final candidates = cachedBest.isNotEmpty ? cachedBest : _results
        .where((r) => r.success && r.profileId.isNotEmpty && r.checkedAt != null && r.checkedAt!.isAfter(freshCutoff))
        .take(16).map((r) => profileById[r.profileId])
        .whereType<SingBoxServerConfig>().toList();
    if (candidates.isEmpty) {
      _snack('Нет проверенных рабочих узлов. Сначала запусти поиск.');
      return;
    }
    try {
      _recordEvent('CONNECT_BEST requested count=${candidates.length}');
      await SingBox.instance.connectToServers(candidates);
      _bestProfiles = candidates;
      if (mounted) setState(() => _message = 'Подключено к проверенным узлам. Автовыбор использует только этот список.');
    } catch (e, st) {
      _recordError('connect_best', e, st);
      if (mounted) setState(() => _message = 'Не удалось подключить проверенные узлы: $e');
    }
  }

  Future<void> _recheckRoute(RouteResult route) async {
    final profile = _firstOrNull(_profiles.where((p) => p.id == route.profileId)) ??
        _firstOrNull(_profiles.where((p) => p.server == route.server && p.port == route.port && p.name == route.name));
    if (profile == null) {
      _snack('Профиль не найден в библиотеке');
      return;
    }
    if (_gameConnections.isNotEmpty) {
      _snack('Повторную проверку отложили до выхода из игры');
      return;
    }
    try {
      if (await SingBox.instance.getConnectionStatus() != SingBoxConnectionStatus.disconnected) {
        await SingBox.instance.disconnect();
      }
      final samples = <int>[];
      String lastError = '';
      for (var i = 0; i < 5; i++) {
        final result = await SingBox.instance.ping(profile, timeout: const Duration(seconds: 6));
        if (result.success) {
          samples.add(result.ping);
        } else {
          lastError = result.errorMessage ?? 'Нет ответа';
        }
      }
      final failures = 5 - samples.length;
      final average = samples.isEmpty ? -1 : (samples.reduce((x, y) => x + y) / samples.length).round();
      final updated = RouteResult(
        profile.name, average, samples.length >= 3,
        samples.length >= 3 ? '' : lastError.isEmpty ? 'Повторная проверка нестабильна' : lastError,
        profileId: profile.id, server: profile.server, port: profile.port,
        protocol: profile.protocol, attempts: 5, failures: failures,
        lossPercent: failures * 20.0, jitterMs: _averageJitter(samples),
        checkedAt: DateTime.now(),
      );
      final index = _results.indexWhere((r) => r.profileId == profile.id);
      if (index >= 0) _results[index] = updated; else _results.add(updated);
      _endpointHistory['${profile.server}:${profile.port}'] = DateTime.now().millisecondsSinceEpoch;
      _results.sort((x, y) {
        if (x.success != y.success) return x.success ? -1 : 1;
        if (x.lossPercent != y.lossPercent) return x.lossPercent.compareTo(y.lossPercent);
        return x.ping.compareTo(y.ping);
      });
      _recordEvent('NODE_RECHECK endpoint=${profile.server}:${profile.port} replies=${samples.length}/5 avg=$average jitter=${updated.jitterMs} failures=$failures/5');
      await _persistDiagnostics();
      if (mounted) setState(() => _message = 'Повторная проверка ${profile.name}: ответов ${samples.length}/5');
    } catch (e, st) {
      _recordError('node_recheck', e, st);
      if (mounted) setState(() => _message = 'Ошибка повторной проверки: $e');
    }
  }

  Future<void> _removeRoute(RouteResult route) async {
    if (_gameConnections.isNotEmpty) {
      _snack('Удаление отложено до завершения игрового трафика');
      return;
    }
    final profile = _firstOrNull(_profiles.where((p) => p.id == route.profileId));
    if (profile == null) return;
    try {
      if (_groups.any((g) => g.selected == profile.name)) {
        await SingBox.instance.disconnect();
      }
      await SingBox.instance.removeServerConfig(profile.id);
      _profiles = await SingBox.instance.getServerConfigs();
      _results.removeWhere((r) => r.profileId == profile.id);
      _bestProfiles.removeWhere((p) => p.id == profile.id);
      _recordEvent('PROFILE_REMOVED name=${profile.name} endpoint=${profile.server}:${profile.port}');
      await _persistDiagnostics();
      if (mounted) setState(() => _message = 'Удалён профиль ${profile.name}');
    } catch (e, st) {
      _recordError('profile_remove', e, st);
      _snack('Не удалось удалить профиль: $e');
    }
  }

  void _snack(String message) => ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('ARENA ROUTE', style: TextStyle(fontWeight: FontWeight.w900, letterSpacing: 1.4))),
      body: !_initialized ? const Center(child: CircularProgressIndicator(color: orange)) :
        IndexedStack(index: _tab, children: [
          _home(), _library(), _reportPage(),
        ]),
      bottomNavigationBar: NavigationBar(
        backgroundColor: panel, indicatorColor: orange.withValues(alpha: .2),
        selectedIndex: _tab, onDestinationSelected: (v) => setState(() => _tab = v),
        destinations: const [
          NavigationDestination(icon: Icon(Icons.power_settings_new), label: 'VPN'),
          NavigationDestination(icon: Icon(Icons.storage), label: 'Библиотека'),
          NavigationDestination(icon: Icon(Icons.receipt_long), label: 'Отчёт'),
        ],
      ),
    );
  }

  Widget _home() => ListView(padding: const EdgeInsets.all(18), children: [
    const SizedBox(height: 12),
    Center(child: InkWell(
      onTap: _toggleVpn,
      borderRadius: BorderRadius.circular(100),
      child: AnimatedContainer(duration: const Duration(milliseconds: 200), width: 150, height: 150,
        decoration: BoxDecoration(
          shape: BoxShape.circle,
          color: _connected && !_searching
              ? Colors.green
              : _status == SingBoxConnectionStatus.disconnected && !_searching
                  ? Colors.red
                  : orange,
          boxShadow: [
            BoxShadow(
              color: (_connected && !_searching
                  ? Colors.green
                  : _status == SingBoxConnectionStatus.disconnected && !_searching
                      ? Colors.red
                      : orange).withValues(alpha: .38),
              blurRadius: 30,
              spreadRadius: 4,
            ),
          ],
        ),
        child: _busy ? const Padding(padding: EdgeInsets.all(52), child: CircularProgressIndicator(color: Colors.white))
          : const Icon(Icons.power_settings_new, size: 76, color: Colors.white)),
    )),
    const SizedBox(height: 24),
    Center(child: Text(_searching ? 'ПОИСК ТУННЕЛЕЙ…' : _connected ? 'VPN ВКЛЮЧЁН' : 'НАЖМИ ДЛЯ ПОДКЛЮЧЕНИЯ',
      style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w800))),
    const SizedBox(height: 18),
    _panelCard(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Row(children: [
        const Icon(Icons.sports_esports, color: orange, size: 20),
        const SizedBox(width: 8),
        const Text('ARENA BREAKOUT', style: TextStyle(color: orange, fontSize: 11, fontWeight: FontWeight.bold)),
      ]),
      const SizedBox(height: 8),
      Text(_gameConnections.isEmpty
        ? 'Активные сетевые соединения игры не обнаружены'
        : 'Игровая сеть активна: ${_gameConnections.length} соединений • UDP: ${_gameConnections.where((c) => c.network == 'udp').length}. Само начало матча этим не подтверждается.'),
      ..._gameConnections.take(3).map((connection) => Padding(
        padding: const EdgeInsets.only(top: 5),
        child: Text('${connection.network.toUpperCase()} • ${connection.displayDestination}',
          style: const TextStyle(color: muted, fontSize: 12)),
      )),
    ])),
    const SizedBox(height: 12),
    _panelCard(Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      const Text('СОСТОЯНИЕ', style: TextStyle(color: muted, fontSize: 11, fontWeight: FontWeight.bold)),
      const SizedBox(height: 6), Text('Текущий маршрут: $_activeRouteName', style: const TextStyle(fontWeight: FontWeight.w600)),
      const SizedBox(height: 10), Text(_message),
      const SizedBox(height: 14),
      Row(mainAxisAlignment: MainAxisAlignment.spaceBetween, children: [
        _metric('ЗАГРУЗКА', _formatSpeed(_stats?.downloadSpeed ?? 0)),
        _metric('ОТДАЧА', _formatSpeed(_stats?.uploadSpeed ?? 0)),
        _metric('ТУННЕЛИ', '${_profiles.length}'),
        _metric('СЕССИЯ', _formatDuration(_stats?.duration ?? Duration.zero)),
      ]),
    ])),
    const SizedBox(height: 12),
    OutlinedButton.icon(onPressed: () => SingBox.instance.openVpnSettings(),
      icon: const Icon(Icons.settings), label: const Text('НАСТРОИТЬ ALWAYS-ON И БЛОКИРОВКУ БЕЗ VPN')),
  ]);

  Widget _reportPage() => ListView(padding: const EdgeInsets.all(16), children: [
    Text('ОТЧЁТ СЕССИИ', style: Theme.of(context).textTheme.titleLarge?.copyWith(fontWeight: FontWeight.bold)),
    const SizedBox(height: 8),
    const Text('Состояние VPN, маршрут, результаты проверок, игровые соединения и события. Секретные ключи и пароли не включаются.', style: TextStyle(color: muted)),
    const SizedBox(height: 14),
    FilledButton.icon(onPressed: () {
      _recordEvent('Отчёт скопирован');
      Clipboard.setData(ClipboardData(text: _buildSessionReport())).then((_) => _snack('Отчёт скопирован в буфер обмена'));
    }, icon: const Icon(Icons.copy), label: const Text('СКОПИРОВАТЬ ТЕКСТ ОТЧЁТА')),
    const SizedBox(height: 14),
    Text('Последняя проверка: $_scanProgress / $_scanTotal', style: const TextStyle(color: muted)),
    Text('Ответили: $_lastRunSucceeded • Без ответа: $_lastRunFailed', style: const TextStyle(color: muted)),
    Text('Технические события и ошибки включены в полный текст отчёта.', style: const TextStyle(color: muted)),
    const SizedBox(height: 10),
    const Text('Контрольный RTT не равен игровому ping.', style: TextStyle(color: muted, fontSize: 12)),
  ]);

  Widget _library() => ListView(padding: const EdgeInsets.all(16), children: [
    Text('БИБЛИОТЕКА МАРШРУТОВ', style: Theme.of(context).textTheme.titleLarge?.copyWith(fontWeight: FontWeight.bold)),
    const SizedBox(height: 10),
    if (_pinnedProfileId != null) Card(color: const Color(0xFF24352B), child: ListTile(
      leading: const Icon(Icons.push_pin, color: Colors.greenAccent),
      title: const Text('ЗАКРЕПЛЁННЫЙ МАРШРУТ'),
      subtitle: Text((_profiles.where((p) => p.id == _pinnedProfileId).isEmpty ? 'Профиль не найден' : '${_profiles.firstWhere((p) => p.id == _pinnedProfileId).name} • ${_profiles.firstWhere((p) => p.id == _pinnedProfileId).server}:${_profiles.firstWhere((p) => p.id == _pinnedProfileId).port}') + (_pinnedBaselineGamePing != null && _pinnedImprovedGamePing != null ? ' • игровой ping ${_pinnedBaselineGamePing} → ${_pinnedImprovedGamePing} мс' : '')),
      trailing: TextButton(onPressed: _unpinRoute, child: const Text('СНЯТЬ')),
    )),
    const SizedBox(height: 6), Text('Сохранено профилей: ${_profiles.length}', style: const TextStyle(color: muted)),
    const SizedBox(height: 6),
    const Text('RTT и сбои — контрольные HTTP-пробы через туннель, не игровой ping и не потери игровых UDP-пакетов.', style: TextStyle(color: muted, fontSize: 12)),
    const SizedBox(height: 14),
    FilledButton.icon(onPressed: _busy ? null : _scanLibrary, icon: const Icon(Icons.speed), label: const Text('ПРОВЕРИТЬ И ОТСОРТИРОВАТЬ')),
    if (_results.any((r) => r.success)) OutlinedButton.icon(onPressed: _busy ? null : _connectBest, icon: const Icon(Icons.flash_on), label: const Text('ПОДКЛЮЧИТЬ ЛУЧШИЙ МАРШРУТ')),
    const SizedBox(height: 12),
    ..._results.map((r) => _routeTile(r)),
    if (_results.isEmpty) const Padding(padding: EdgeInsets.all(24), child: Text('Пока нет результатов проверки. Запусти поиск туннелей.', textAlign: TextAlign.center, style: TextStyle(color: muted))),
  ]);

  Widget _searchPage() => ListView(padding: const EdgeInsets.all(16), children: [
    Text('АВТОМАТИЧЕСКИЙ ПОИСК', style: Theme.of(context).textTheme.titleLarge?.copyWith(fontWeight: FontWeight.bold)),
    const SizedBox(height: 8),
    const Text('WARP — только один источник. Поиск также проверяет все профили из добавленных подписок и источников: разные провайдеры, протоколы и адреса.', style: TextStyle(color: muted)),
    const SizedBox(height: 6),
    const Text('300/975 — лимит адресов WARP за запуск. Все профили из подписок проверяются дополнительно, с их собственными IP, портами и протоколами. Если WARP недоступен, поиск всё равно проверяет остальные источники. Случайные открытые порты не считаются VPN-узлами.', style: TextStyle(color: muted, fontSize: 12)),
    const SizedBox(height: 12),
    TextField(controller: _subscriptionController, keyboardType: TextInputType.url,
      decoration: const InputDecoration(labelText: 'Ссылка на подписку узлов', hintText: 'https://…')),
    const SizedBox(height: 8),
    OutlinedButton.icon(onPressed: _busy ? null : _addSubscription,
      icon: const Icon(Icons.add_link), label: const Text('ДОБАВИТЬ ИСТОЧНИК УЗЛОВ')),
    const SizedBox(height: 6),
    const Text('RTT и сбои — контрольные пробы, а не игровой ping и не реальные потери UDP-пакетов Arena Breakout.', style: TextStyle(color: muted, fontSize: 12)),
    const SizedBox(height: 12),
    SegmentedButton<int>(
      segments: const [
        ButtonSegment(value: 8, label: Text('8 кандидатов')),
        ButtonSegment(value: 16, label: Text('16 кандидатов')),
        ButtonSegment(value: 24, label: Text('24 кандидата')),
      ],
      selected: {_candidateCount},
      onSelectionChanged: (values) => setState(() => _candidateCount = values.first),
    ),
    const SizedBox(height: 16),
    FilledButton.icon(onPressed: _searching || _busy ? null : _startSearch,
      icon: const Icon(Icons.radar), label: Text(_searching ? 'ПОИСК И ПРОВЕРКА…' : 'НАЙТИ И СРАВНИТЬ МАРШРУТЫ')),
    const SizedBox(height: 14),
    if (_scanTotal > 0) LinearProgressIndicator(value: _scanProgress / _scanTotal, color: orange, backgroundColor: panel),
    if (_scanTotal > 0) Padding(padding: const EdgeInsets.only(top: 8), child: Text('Проверено: $_scanProgress / $_scanTotal')),
    const SizedBox(height: 10), Text(_message, style: const TextStyle(color: muted)),
    const SizedBox(height: 14),
    ..._results.take(100).map((r) => _routeTile(r)),
  ]);

  Future<void> _connectRoute(RouteResult route) async {
    if (_gameConnections.isNotEmpty) {
      _snack('Маршрут нельзя менять во время игрового матча');
      return;
    }
    final profile = _firstOrNull(_profiles.where((p) => p.id == route.profileId));
    if (profile == null) {
      _snack('Профиль не найден');
      return;
    }
    try {
      await SingBox.instance.connectToServers([profile]);
      _bestProfiles = [profile];
      _recordEvent('CONNECT_SINGLE_NODE profile=${profile.name} endpoint=${profile.server}:${profile.port}');
      if (mounted) setState(() => _message = 'Подключено через ${profile.name}');
    } catch (e, st) {
      _recordError('connect_single_node', e, st);
      _snack('Не удалось подключиться: $e');
    }
  }

  void _copyRouteReport(RouteResult r) {
    final report = [
      'NODE REPORT',
      'Name: ${r.name}',
      'Endpoint: ${r.server}:${r.port}',
      'Protocol: ${r.protocol}',
      'Profile ID: ${r.profileId}',
      'Status: ${r.success ? 'RESPONDED' : 'NO RESPONSE'}',
      'Control RTT: ${r.ping} ms',
      'Jitter: ${r.jitterMs < 0 ? 'not measured' : r.jitterMs.toString() + ' ms'}',
      'Control probe failures: ${r.failures}/${r.attempts} (${r.lossPercent < 0 ? 'not measured' : r.lossPercent.toStringAsFixed(1) + '%'})',
      'Last checked: ${r.checkedAt?.toIso8601String() ?? 'unknown'}',
      'Error: ${r.message}',
      'NOTE: These are control-node probes, not Arena Breakout game ping or actual game packet loss.',
    ].join('\n');
    Clipboard.setData(ClipboardData(text: report)).then((_) => _snack('Отчёт узла скопирован'));
  }

  void _showRouteDetails(RouteResult r) {
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: panel,
      builder: (context) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.all(20),
          child: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text(r.name, style: const TextStyle(fontSize: 19, fontWeight: FontWeight.bold)),
            const SizedBox(height: 14),
            _detailLine('Адрес и порт', r.endpoint),
            _detailLine('Протокол', r.protocol.isEmpty ? 'неизвестен' : r.protocol),
            _detailLine('Состояние', r.success ? 'Отвечает' : 'Нет ответа'),
            _detailLine('Контрольный RTT', r.ping < 0 ? '—' : '${r.ping} мс'),
            _detailLine('Jitter', r.jitterMs < 0 ? 'Не измерялся' : '${r.jitterMs} мс'),
            _detailLine('Сбои контрольных проб', '${r.failures} из ${r.attempts} (${r.lossPercent < 0 ? 'не измерено' : r.lossPercent.toStringAsFixed(1) + '%'})'),
            _detailLine('Последняя проверка', r.checkedAt?.toLocal().toString() ?? 'Нет данных'),
            _detailLine('Профиль ID', r.profileId.isEmpty ? '—' : r.profileId),
            if (r.message.isNotEmpty) _detailLine('Последняя ошибка', r.message),
            const SizedBox(height: 12),
            const Text('Потери здесь — доля неудачных контрольных проб. Это не реальные потери игровых UDP-пакетов.', style: TextStyle(color: muted, fontSize: 12)),
            const SizedBox(height: 10),
          ]),
        ),
      ),
    );
  }

  Widget _detailLine(String label, String value) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 5),
    child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
      SizedBox(width: 150, child: Text(label, style: const TextStyle(color: muted, fontSize: 12))),
      Expanded(child: SelectableText(value, style: const TextStyle(fontSize: 13))),
    ]),
  );

  Widget _routeTile(RouteResult r) {
    final jitterText = r.jitterMs < 0 ? '—' : '${r.jitterMs} мс';
    final attemptsText = r.attempts > 1
        ? 'сбои проб ${r.failures}/${r.attempts}'
        : (r.success ? 'контрольная проба OK' : 'контрольная проба: нет ответа');
    final active = _groups.any((g) => g.selected == r.name);
    return Card(
      child: ListTile(
        leading: Icon(r.success ? Icons.check_circle : Icons.error_outline,
          color: r.success ? Colors.greenAccent : Colors.redAccent),
        title: Text(r.name, maxLines: 1, overflow: TextOverflow.ellipsis),
        subtitle: Text(
          '${r.endpoint} • ${r.protocol} • ${r.success ? 'RTT ${r.ping} мс' : 'Нет ответа'} • jitter $jitterText • $attemptsText',
          maxLines: 2, overflow: TextOverflow.ellipsis,
        ),
        trailing: Row(mainAxisSize: MainAxisSize.min, children: [
          if (active) const Padding(
            padding: EdgeInsets.only(right: 4),
            child: Text('АКТИВЕН', style: TextStyle(color: Colors.greenAccent, fontWeight: FontWeight.bold, fontSize: 10)),
          ),
          PopupMenuButton<String>(
            tooltip: 'Действия с узлом',
            onSelected: (action) {
              switch (action) {
                case 'pin': unawaited(_pinRoute(r)); break;
                case 'details': _showRouteDetails(r); break;
                case 'recheck': unawaited(_recheckRoute(r)); break;
                case 'copy': _copyRouteReport(r); break;
                case 'connect': unawaited(_connectRoute(r)); break;
                case 'delete': unawaited(_removeRoute(r)); break;
              }
            },
            itemBuilder: (_) => [
              PopupMenuItem(value: 'pin', child: Text(_pinnedProfileId == r.profileId ? 'Уже закреплён' : 'Закрепить маршрут')),
              const PopupMenuItem(value: 'details', child: Text('Подробности')),
              PopupMenuItem(value: 'recheck', child: Text('Проверить ещё раз (5 проб)')),
              PopupMenuItem(value: 'copy', child: Text('Скопировать отчёт узла')),
              PopupMenuItem(value: 'connect', child: Text('Подключиться через узел')),
              PopupMenuItem(value: 'delete', child: Text('Удалить из библиотеки')),
            ],
          ),
        ]),
      ),
    );
  }
  Widget _panelCard(Widget child) => Card(child: Padding(padding: const EdgeInsets.all(16), child: child));
  Widget _metric(String title, String value) => Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
    Text(title, style: const TextStyle(color: muted, fontSize: 10, fontWeight: FontWeight.bold)),
    const SizedBox(height: 4), Text(value, style: const TextStyle(fontSize: 17, fontWeight: FontWeight.bold)),
  ]);
  String _formatSpeed(int value) => value >= 1024*1024 ? '${(value/1024/1024).toStringAsFixed(1)} MB/s' : value >= 1024 ? '${(value/1024).toStringAsFixed(1)} KB/s' : '$value B/s';
  String _formatDuration(Duration d) => '${d.inHours.toString().padLeft(2, '0')}:${(d.inMinutes % 60).toString().padLeft(2, '0')}:${(d.inSeconds % 60).toString().padLeft(2, '0')}';
}

T? _firstOrNull<T>(Iterable<T> values) {
  final iterator = values.iterator;
  return iterator.moveNext() ? iterator.current : null;
}
