import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:sing_box/sing_box.dart';

const _gamePackage = 'com.proximabeta.mf.uamo';
const _orange = Color(0xFFFF6A00);
const _background = Color(0xFF17191D);
const _panel = Color(0xFF242830);

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  await SingBox.instance.initialize(const SingBoxOptions(
    android: SingBoxAndroidOptions(
      notificationTitle: 'Arena Route',
      stopActionTitle: 'Отключить',
      notificationChannelName: 'Arena Route VPN',
    ),
  ));
  runApp(const ArenaRouteApp());
}

class ArenaRouteApp extends StatelessWidget {
  const ArenaRouteApp({super.key});

  @override
  Widget build(BuildContext context) => MaterialApp(
    debugShowCheckedModeBanner: false,
    title: 'Arena Route',
    theme: ThemeData(
      brightness: Brightness.dark,
      scaffoldBackgroundColor: _background,
      colorScheme: ColorScheme.fromSeed(
        seedColor: _orange,
        brightness: Brightness.dark,
        surface: _panel,
      ),
      appBarTheme: const AppBarTheme(
        backgroundColor: _background,
        foregroundColor: Colors.white,
        elevation: 0,
      ),
      cardTheme: CardThemeData(
        color: _panel,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18)),
      ),
      useMaterial3: true,
    ),
    home: const Dashboard(),
  );
}

class Dashboard extends StatefulWidget {
  const Dashboard({super.key});

  @override
  State<Dashboard> createState() => _DashboardState();
}

class _DashboardState extends State<Dashboard> {
  StreamSubscription<SingBoxConnectionStatus>? _statusSub;
  StreamSubscription<SingBoxConnectionStats>? _statsSub;
  StreamSubscription<List<SingBoxConnection>>? _connectionsSub;

  SingBoxConnectionStatus _status = SingBox.instance.status;
  SingBoxConnectionStats? _stats;
  List<SingBoxConnection> _gameConnections = [];
  List<SingBoxServerConfig> _profiles = [];
  String? _selectedProfileId;
  String _message = 'Готов к сбору сетевой картины';
  bool _busy = false;
  bool _baselineStarted = false;
  DateTime? _sessionStarted;
  int _sentBytes = 0;
  int _receivedBytes = 0;
  final Map<String, List<int>> _connectionTotals = {};
  final List<String> _events = [];
  final Map<String, Map<String, dynamic>> _observedDestinations = {};
  final Map<String, SingBoxPingResult> _probeResults = {};
  final TextEditingController _baselinePingController = TextEditingController();
  final TextEditingController _candidatePingController = TextEditingController();
  String? _previousProfileId;
  String? _pinnedProfileId;
  int? _baselineGamePing;
  bool _scanning = false;
  bool get _isPinned => _pinnedProfileId != null;

  List<SingBoxServerConfig> get _sortedProfiles {
    final items = [..._profiles];
    items.sort((a, b) {
      final ar = _probeResults[a.id];
      final br = _probeResults[b.id];
      if (a.id == 'arena-direct-baseline') return -1;
      if (b.id == 'arena-direct-baseline') return 1;
      if (ar?.success == true && br?.success != true) return -1;
      if (br?.success == true && ar?.success != true) return 1;
      if (ar?.success == true && br?.success == true) return ar!.ping.compareTo(br!.ping);
      if (ar != null && br == null) return -1;
      if (br != null && ar == null) return 1;
      return a.name.compareTo(b.name);
    });
    return items;
  }

  bool get _connected => _status == SingBoxConnectionStatus.connected;
  bool _gameTrafficCaptured = false;
  bool get _gameSeen => _gameTrafficCaptured;

  @override
  void initState() {
    super.initState();
    _statusSub = SingBox.instance.watchConnectionStatus().listen((s) {
      if (!mounted) return;
      setState(() => _status = s);
      _event('VPN_STATUS ${s.name}');
    });
    _statsSub = SingBox.instance.watchConnectionStats().listen((s) {
      if (mounted) setState(() => _stats = s);
    });
    _connectionsSub = SingBox.instance.watchConnections().listen(_onConnections);
    _initializeApp();
  }

  Future<void> _initializeApp() async {
    try {
      // Only Arena Breakout is routed through this VPN. Other phone apps stay direct.
      await SingBox.instance.setProxyApps(const [_gamePackage]);
      await SingBox.instance.saveSettings(const SingBoxSettings(
        autoConnectOnStart: false,
        startOnBoot: false,
        allowBypass: false,
      ));
      _profiles = await SingBox.instance.getServerConfigs();
      // Remove synthetic WARP candidates left by the previous experimental build.
      // User-imported provider profiles are preserved.
      for (final stale in _profiles.where((p) => p.name.startsWith('WARP-')).toList()) {
        await SingBox.instance.removeServerConfig(stale.id);
      }
      _profiles = await SingBox.instance.getServerConfigs();
      final active = await SingBox.instance.getActiveServerConfig();
      final direct = _profiles.where((p) => p.id == 'arena-direct-baseline').firstOrNull;
      if (direct == null) {
        await SingBox.instance.addServerConfig(SingBoxServerConfig.fromOutbound(
          const {'type': 'direct', 'tag': 'Arena-Direct-Baseline'},
          id: 'arena-direct-baseline',
          name: 'Исходный маршрут (без прокси)',
        ));
        _profiles = await SingBox.instance.getServerConfigs();
      }
      if (mounted) setState(() {
        _selectedProfileId = active?.id ?? 'arena-direct-baseline';
        _pinnedProfileId = active != null && active.id != 'arena-direct-baseline' ? active.id : null;
        _message = 'Готово. Сначала снимем исходную сетевую картину.';
      });
    } catch (e) {
      if (mounted) setState(() => _message = 'Ошибка инициализации: $e');
      _event('INIT_ERROR $e');
    }
  }

  void _onConnections(List<SingBoxConnection> connections) {
    // The VPN is configured in selected-app mode for Arena Breakout only.
    // If Android process attribution is unavailable, TUN connections still
    // belong to the only proxied app and can be observed safely.
    final game = connections.where((c) =>
      c.processName == _gamePackage ||
      (c.processName?.contains(_gamePackage) ?? false) ||
      (c.processName == null && c.inboundType == 'tun')
    ).toList();

    for (final c in game) {
      final old = _connectionTotals[c.id] ?? const [0, 0];
      final up = c.uploadTotal;
      final down = c.downloadTotal;
      _sentBytes += (up - old[0]).clamp(0, 1 << 60).toInt();
      _receivedBytes += (down - old[1]).clamp(0, 1 << 60).toInt();
      _connectionTotals[c.id] = [up, down];
      final key = '${c.network}|${c.destination}|${c.domain}';
      final prior = _observedDestinations[key];
      _observedDestinations[key] = {
        'network': c.network,
        'destination': c.displayDestination,
        'firstSeen': prior?['firstSeen'] ?? c.createdAt.toIso8601String(),
        'lastSeen': DateTime.now().toIso8601String(),
        'upload': c.uploadTotal,
        'download': c.downloadTotal,
        'outbound': c.outbound,
        'process': c.processName ?? 'TUN selected-app',
      };
    }
    if (_connectionTotals.length > 5000) _connectionTotals.clear();

    final signature = game.map((c) => '${c.network}:${c.displayDestination} via ${c.outbound}').toSet().join(' | ');
    if (game.isNotEmpty) _gameTrafficCaptured = true;
    if (game.isNotEmpty && !_baselineStarted) {
      _baselineStarted = true;
      _sessionStarted ??= DateTime.now();
      _event('FIRST_GAME_TRAFFIC $signature');
    }
    if (mounted) setState(() => _gameConnections = game);
  }

  void _event(String value) {
    _events.add('${DateTime.now().toIso8601String()} $value');
    if (_events.length > 1200) _events.removeRange(0, _events.length - 1200);
  }

  Future<void> _startBaseline() async {
    if (_busy) return;
    setState(() { _busy = true; _message = 'Поднимаем прямой маршрут для исходного замера…'; });
    try {
      final direct = (await SingBox.instance.getServerConfig('arena-direct-baseline'));
      if (direct == null) throw Exception('Не найден профиль исходного маршрута');
      await SingBox.instance.connectToServer(direct);
      _sessionStarted = DateTime.now();
      _sentBytes = 0;
      _receivedBytes = 0;
      _connectionTotals.clear();
      _baselineStarted = true;
      _event('BASELINE_TUNNEL_STARTED direct=true game_only=true');
      if (mounted) setState(() => _message = 'Исходный маршрут включён. Запусти Arena Breakout — собираем её реальные соединения.');
    } catch (e) {
      _event('BASELINE_START_ERROR $e');
      if (mounted) setState(() => _message = 'Не удалось запустить исходный маршрут: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _toggleVpn() async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      if (_connected || _status == SingBoxConnectionStatus.connecting) {
        await SingBox.instance.disconnect();
        _event('VPN_STOPPED');
        if (mounted) setState(() => _message = 'VPN отключён');
      } else {
        await _startBaseline();
      }
    } catch (e) {
      _event('VPN_TOGGLE_ERROR $e');
      if (mounted) setState(() => _message = 'Ошибка VPN: $e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _importProfiles() async {
    final controller = TextEditingController();
    final text = await showDialog<String>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Добавить VPN-профили'),
        content: SizedBox(
          width: 500,
          child: TextField(
            controller: controller,
            minLines: 5,
            maxLines: 10,
            decoration: const InputDecoration(
              hintText: 'Вставь ссылки VLESS / VMess / Trojan / WireGuard или подписку',
              border: OutlineInputBorder(),
            ),
          ),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context), child: const Text('Отмена')),
          FilledButton(onPressed: () => Navigator.pop(context, controller.text), child: const Text('Импортировать')),
        ],
      ),
    );
    if (text == null || text.trim().isEmpty) return;
    setState(() { _busy = true; _message = 'Импортируем профили…'; });
    try {
      final imported = await SingBox.instance.importServerConfigs(text);
      _profiles = await SingBox.instance.getServerConfigs();
      _event('PROFILES_IMPORTED count=${imported.length}');
      if (mounted) setState(() => _message = 'Добавлено профилей: ${imported.length}');
    } catch (e) {
      if (mounted) setState(() => _message = 'Ошибка импорта: $e');
      _event('IMPORT_ERROR $e');
    } finally {
      controller.dispose();
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _scanCandidates() async {
    if (_busy || _scanning || _isPinned) return;
    final candidates = _profiles.where((p) => p.id != 'arena-direct-baseline' && p.enabled && !p.isFullConfig).toList();
    if (candidates.isEmpty) {
      setState(() => _message = 'Сначала добавь VPN-профили через кнопку +');
      return;
    }
    if (_gameConnections.any((c) => c.isActive)) {
      setState(() => _message = 'Сначала выйди из матча. Для проверки кандидатов VPN временно перезапустится.');
      return;
    }
    final restoreId = _selectedProfileId;
    setState(() { _scanning = true; _message = 'Останавливаем туннель для независимой проверки маршрутов…'; _probeResults.clear(); });
    _event('CANDIDATE_SCAN_STARTED count=${candidates.length}');
    try {
      if (_connected) await SingBox.instance.disconnect();
      if (mounted) setState(() => _message = 'Проверяем профили через отдельный тестовый туннель…');
      final results = await SingBox.instance.pingServers(
        candidates,
        method: SingBoxPingMethod.proxyHead,
        concurrency: 2,
        timeout: const Duration(seconds: 8),
      ).toList();
      for (final result in results) {
        if (result.serverId != null) _probeResults[result.serverId!] = result;
        _event('PREFILTER id=${result.serverId} success=${result.success} ms=${result.ping} method=${result.method.name} error=${result.errorMessage ?? ''}');
      }
      final successful = results.where((r) => r.success).length;
      if (restoreId != null) {
        final restore = await SingBox.instance.getServerConfig(restoreId);
        if (restore != null) await SingBox.instance.connectToServer(restore);
      }
      if (mounted) setState(() => _message = 'Проверка завершена: ответили $successful из ${candidates.length}. Исходный маршрут восстановлен. Тестовые ms — не игровой ping.');
    } catch (e) {
      _event('CANDIDATE_SCAN_ERROR $e');
      if (mounted) setState(() => _message = 'Ошибка проверки маршрутов: $e');
      try {
        if (restoreId != null) {
          final restore = await SingBox.instance.getServerConfig(restoreId);
          if (restore != null && !_connected) await SingBox.instance.connectToServer(restore);
        }
      } catch (restoreError) {
        _event('SCAN_RESTORE_ERROR $restoreError');
      }
    } finally {
      if (mounted) setState(() => _scanning = false);
    }
  }

  Future<void> _recordBaselinePing() async {
    final value = int.tryParse(_baselinePingController.text.trim());
    if (value == null || value <= 0 || value > 3000) {
      setState(() => _message = 'Введи исходный ping из игры в миллисекундах.');
      return;
    }
    setState(() { _baselineGamePing = value; _message = 'Исходный игровой ping сохранён: $value мс'; });
    _event('GAME_PING_BASELINE ms=$value');
  }

  Future<void> _compareAndPin() async {
    final value = int.tryParse(_candidatePingController.text.trim());
    if (value == null || value <= 0 || value > 3000) {
      setState(() => _message = 'Введи текущий ping из игры в миллисекундах.');
      return;
    }
    if (_baselineGamePing == null) {
      setState(() => _message = 'Сначала сохрани исходный ping.');
      return;
    }
    if (_selectedProfileId == null || _selectedProfileId == 'arena-direct-baseline') {
      setState(() => _message = 'Сначала подключи альтернативный маршрут.');
      return;
    }
    if (value < _baselineGamePing!) {
      setState(() {
        _pinnedProfileId = _selectedProfileId;
        _message = 'Маршрут закреплён: игровой ping улучшился с ${_baselineGamePing} до $value мс.';
      });
      _event('ROUTE_PINNED id=$_pinnedProfileId baseline_ms=$_baselineGamePing candidate_ms=$value');
    } else {
      final previous = _previousProfileId ?? 'arena-direct-baseline';
      final candidateId = _selectedProfileId;
      final rollback = await SingBox.instance.getServerConfig(previous);
      if (rollback != null) {
        final savedPrevious = _previousProfileId;
        await _connectProfile(rollback);
        _previousProfileId = savedPrevious;
        _event('AUTO_ROLLBACK from=$candidateId to=$previous baseline_ms=$_baselineGamePing candidate_ms=$value');
      }
      if (mounted) setState(() => _message = 'Маршрут не улучшил игровой ping ($value мс). Возвращён предыдущий маршрут.');
    }
  }

  Future<void> _unpin() async {
    setState(() { _pinnedProfileId = null; _message = 'Закрепление снято. Можно снова проверять кандидатов.'; });
    _event('ROUTE_UNPINNED');
  }

  Future<void> _connectProfile(SingBoxServerConfig profile) async {
    if (_busy) return;
    final previous = _selectedProfileId ?? 'arena-direct-baseline';
    setState(() { _busy = true; _message = 'Подключаем маршрут: ${profile.name}…'; });
    try {
      await SingBox.instance.connectToServer(profile);
      _previousProfileId = previous == profile.id ? _previousProfileId : previous;
      _selectedProfileId = profile.id;
      _sessionStarted = DateTime.now();
      _sentBytes = 0;
      _receivedBytes = 0;
      _connectionTotals.clear();
      _event('ROUTE_APPLIED id=${profile.id} name=${profile.name} game_only=true');
      if (mounted) setState(() => _message = 'Маршрут включён. Сравни пинг непосредственно в игре.');
    } catch (e) {
      _event('ROUTE_APPLY_ERROR id=${profile.id} error=$e');
      final fallbackId = _previousProfileId;
      if (fallbackId != null && fallbackId != profile.id) {
        try {
          final fallback = await SingBox.instance.getServerConfig(fallbackId);
          if (fallback != null) {
            await SingBox.instance.connectToServer(fallback);
            _selectedProfileId = fallback.id;
            _event('CONNECT_FAILURE_ROLLBACK to=$fallbackId');
          }
        } catch (rollbackError) {
          _event('CONNECT_FAILURE_ROLLBACK_ERROR $rollbackError');
        }
      }
      if (mounted) setState(() => _message = 'Не удалось подключить маршрут: $e. Выполнена попытка возврата.');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  String _report() {
    final lines = _gameConnections.map((c) =>
      '${c.network.toUpperCase()} ${c.displayDestination} | process=${c.processName ?? 'unknown'} | via=${c.outbound} | up=${c.uploadTotal} B | down=${c.downloadTotal} B | upSpeed=${c.uploadSpeed} B/s | downSpeed=${c.downloadSpeed} B/s'
    ).join('\n');
    return [
      'ARENA ROUTE — SESSION REPORT',
      'Generated: ${DateTime.now().toIso8601String()}',
      'Started: ${_sessionStarted?.toIso8601String() ?? 'not started'}',
      'VPN: ${_status.name}',
      'Selected route: ${_profiles.where((p) => p.id == _selectedProfileId).map((p) => p.name).firstOrNull ?? 'none'}',
      'Game package: $_gamePackage',
      'Game connections currently visible: ${_gameConnections.length}',
      'Game traffic totals observed: upload=$_sentBytes bytes; download=$_receivedBytes bytes',
      'Game ping baseline entered by user: ${_baselineGamePing ?? 'not set'} ms',
      'Pinned profile: ${_pinnedProfileId ?? 'none'}',
      'Precheck results (proxy URL test, NOT game ping):',
      _probeResults.entries.map((e) => '${e.key}: ${e.value.success ? '${e.value.ping} ms' : 'FAILED ${e.value.errorMessage ?? ''}'}').join('\n'),
      'Observed unique game destinations: ${_observedDestinations.length}',
      'VPN interface totals: upload=${_stats?.uploadTotal ?? 0}; download=${_stats?.downloadTotal ?? 0}',
      'OBSERVED GAME DESTINATIONS:',
      _observedDestinations.isEmpty
          ? '(no destinations observed yet)'
          : _observedDestinations.entries.map((e) => '${e.key} | ${e.value}').join('\n'),
      'CURRENT GAME CONNECTIONS:',
      lines.isEmpty ? '(no game connections detected yet)' : lines,
      'EVENTS:',
      _events.join('\n'),
      'LIMITATIONS: byte counters prove traffic was handled by the VPN core, not that each UDP packet reached the game server. This build does not claim packet loss or server RTT from byte totals.',
    ].join('\n');
  }

  Future<void> _copyReport() async {
    await Clipboard.setData(ClipboardData(text: _report()));
    if (mounted) ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Отчёт скопирован')));
  }

  @override
  void dispose() {
    _statusSub?.cancel();
    _statsSub?.cancel();
    _connectionsSub?.cancel();
    _baselinePingController.dispose();
    _candidatePingController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final selected = _profiles.where((p) => p.id == _selectedProfileId).map((p) => p.name).firstOrNull ?? 'Не выбран';
    return Scaffold(
      appBar: AppBar(
        title: const Row(children: [
          Icon(Icons.radar, color: _orange),
          SizedBox(width: 10),
          Text('ARENA ROUTE  •  v1', style: TextStyle(fontWeight: FontWeight.w800, letterSpacing: 1.2)),
        ]),
        actions: [
          IconButton(onPressed: _busy ? null : _importProfiles, icon: const Icon(Icons.add_link), tooltip: 'Добавить маршруты'),
          IconButton(onPressed: _copyReport, icon: const Icon(Icons.copy), tooltip: 'Скопировать отчёт'),
        ],
      ),
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.all(16),
          children: [
            _statusCard(selected),
            const SizedBox(height: 12),
            _trafficCard(),
            const SizedBox(height: 12),
            _gameCard(),
            const SizedBox(height: 12),
            _routesCard(),
            const SizedBox(height: 12),
            _decisionCard(),
            const SizedBox(height: 12),
            Card(
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  const Text('ПОРЯДОК РАБОТЫ', style: TextStyle(fontWeight: FontWeight.bold, color: _orange)),
                  const SizedBox(height: 8),
                  const Text('1. Снимаем исходный обмен Arena через прямой маршрут.'),
                  const Text('2. Запоминаем реальные адреса, протоколы и объёмы трафика.'),
                  const Text('3. Только после обнаружения игры проверяем альтернативные профили.'),
                  const Text('4. Подключаем маршрут и сравниваем игровой ping.'),
                  const Text('5. Если ping лучше — закрепляем; если хуже — возвращаем исходный.'),
                ]),
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _statusCard(String selected) => Card(
    child: Padding(
      padding: const EdgeInsets.all(18),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Icon(_connected ? Icons.shield : Icons.shield_outlined, color: _connected ? Colors.greenAccent : Colors.redAccent, size: 30),
          const SizedBox(width: 10),
          Expanded(child: Text(_connected ? 'VPN ПОДКЛЮЧЁН' : 'VPN ОТКЛЮЧЁН', style: const TextStyle(fontWeight: FontWeight.bold, fontSize: 17))),
          Text(_status.name.toUpperCase(), style: const TextStyle(color: Colors.white54, fontSize: 11)),
        ]),
        const SizedBox(height: 10),
        Text(_message, style: const TextStyle(color: Colors.white70)),
        const SizedBox(height: 8),
        Text('Текущий маршрут: $selected', style: const TextStyle(color: Colors.white54)),
        const SizedBox(height: 16),
        SizedBox(
          width: double.infinity,
          height: 54,
          child: FilledButton(
            style: FilledButton.styleFrom(
              backgroundColor: _connected ? Colors.red.shade700 : Colors.green.shade700,
              foregroundColor: Colors.white,
            ),
            onPressed: _busy ? null : (_connected ? _toggleVpn : _startBaseline),
            child: Text(_busy ? 'ПОДОЖДИ…' : (_connected ? 'ОТКЛЮЧИТЬ VPN' : 'ЗАПУСТИТЬ СБОР ТРАФИКА')),
          ),
        ),
      ]),
    ),
  );

  Widget _trafficCard() => Card(
    child: Padding(
      padding: const EdgeInsets.all(16),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        const Text('ОБМЕН ДАННЫМИ ARENA', style: TextStyle(color: _orange, fontWeight: FontWeight.bold)),
        const SizedBox(height: 12),
        Row(children: [
          Expanded(child: _metric('ОТПРАВЛЕНО', _formatBytes(_sentBytes), Icons.arrow_upward)),
          Expanded(child: _metric('ПОЛУЧЕНО', _formatBytes(_receivedBytes), Icons.arrow_downward)),
        ]),
        const SizedBox(height: 8),
        Text('Скорость VPN: ↑ ${_formatBytes(_stats?.uploadSpeed ?? 0)}/с   ↓ ${_formatBytes(_stats?.downloadSpeed ?? 0)}/с',
          style: const TextStyle(color: Colors.white54, fontSize: 12)),
      ]),
    ),
  );

  Widget _metric(String label, String value, IconData icon) => Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
    Row(children: [Icon(icon, color: _orange, size: 16), const SizedBox(width: 5), Text(label, style: const TextStyle(color: Colors.white54, fontSize: 11))]),
    const SizedBox(height: 5),
    Text(value, style: const TextStyle(fontSize: 23, fontWeight: FontWeight.bold)),
  ]);

  Widget _gameCard() => Card(
    child: Padding(
      padding: const EdgeInsets.all(16),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          const Text('СОЕДИНЕНИЯ ИГРЫ', style: TextStyle(color: _orange, fontWeight: FontWeight.bold)),
          const Spacer(),
          Icon(_gameSeen ? Icons.check_circle : Icons.hourglass_empty, color: _gameSeen ? Colors.greenAccent : Colors.white38, size: 18),
          const SizedBox(width: 5),
          Text(_gameSeen ? 'ИГРА ОБНАРУЖЕНА' : 'ОЖИДАНИЕ ИГРЫ', style: const TextStyle(fontSize: 10, color: Colors.white60)),
        ]),
        const SizedBox(height: 10),
        if (_gameConnections.isEmpty)
          const Text('Пока нет соединений, распознанных как Arena Breakout. Запусти игру при включённом VPN.',
            style: TextStyle(color: Colors.white54))
        else
          ..._gameConnections.take(12).map((c) => Padding(
            padding: const EdgeInsets.symmetric(vertical: 5),
            child: Row(children: [
              Icon(c.network == 'udp' ? Icons.bolt : Icons.cable, color: _orange, size: 16),
              const SizedBox(width: 8),
              Expanded(child: Text(c.displayDestination, overflow: TextOverflow.ellipsis)),
              Text(c.network.toUpperCase(), style: const TextStyle(color: Colors.white54, fontSize: 10)),
            ]),
          )),
        const SizedBox(height: 6),
        const Text('Пинг и потери не вычисляются из объёма трафика: здесь показываются только реальные счётчики соединений.',
          style: TextStyle(color: Colors.white38, fontSize: 11)),
      ]),
    ),
  );

  Widget _routesCard() => Card(
    child: Padding(
      padding: const EdgeInsets.all(16),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          const Text('БИБЛИОТЕКА МАРШРУТОВ', style: TextStyle(color: _orange, fontWeight: FontWeight.bold)),
          const Spacer(),
          Text('${_profiles.length}', style: const TextStyle(color: Colors.white54)),
        ]),
        const SizedBox(height: 8),
        Row(children: [
          Expanded(child: Text(_scanning ? 'ПРОВЕРЯЕМ…' : 'ПРЕДВАРИТЕЛЬНАЯ ПРОВЕРКА', style: const TextStyle(color: Colors.white54, fontSize: 11))),
          TextButton.icon(
            onPressed: _busy || _scanning || _isPinned ? null : _scanCandidates,
            icon: const Icon(Icons.radar, size: 16),
            label: const Text('Проверить'),
          ),
        ]),
        if (_profiles.isEmpty) const Text('Добавь свои VPN-ссылки через кнопку +', style: TextStyle(color: Colors.white54)),
        ..._sortedProfiles.map((p) => ListTile(
          contentPadding: EdgeInsets.zero,
          leading: Icon(p.id == _selectedProfileId ? Icons.radio_button_checked : Icons.radio_button_off, color: p.id == _selectedProfileId ? _orange : Colors.white38),
          title: Text(p.name, maxLines: 1, overflow: TextOverflow.ellipsis),
          subtitle: Text(
            '${p.protocol} • ${p.server}:${p.port}${_probeResults[p.id] == null ? '' : _probeResults[p.id]!.success ? ' • ${_probeResults[p.id]!.ping} ms precheck' : ' • недоступен'}',
            maxLines: 1, overflow: TextOverflow.ellipsis,
          ),
          trailing: IconButton(
            icon: Icon(p.id == _pinnedProfileId ? Icons.push_pin : Icons.play_arrow, color: p.id == _pinnedProfileId ? _orange : null),
            onPressed: _busy || !_gameSeen || _isPinned || p.id == 'arena-direct-baseline' || _probeResults[p.id]?.success == false ? null : () => _connectProfile(p),
            tooltip: 'Подключить для проверки в игре',
          ),
        )),
        if (!_gameSeen) const Text('Переключение на альтернативный маршрут станет доступно после обнаружения игрового трафика.',
          style: TextStyle(color: Colors.white38, fontSize: 11)),
      ]),
    ),
  );

  Widget _decisionCard() => Card(
    child: Padding(
      padding: const EdgeInsets.all(16),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        const Text('СРАВНЕНИЕ И ЗАКРЕПЛЕНИЕ', style: TextStyle(color: _orange, fontWeight: FontWeight.bold)),
        const SizedBox(height: 6),
        const Text('Введи цифры ping, которые показывает сама Arena Breakout. Проверка маршрутов выше — только предварительная проверка прокси.',
          style: TextStyle(color: Colors.white54, fontSize: 12)),
        const SizedBox(height: 12),
        TextField(
          controller: _baselinePingController,
          keyboardType: TextInputType.number,
          decoration: InputDecoration(
            labelText: 'Исходный ping в игре, мс',
            hintText: 'Например, 98',
            border: const OutlineInputBorder(),
            suffixIcon: IconButton(onPressed: _recordBaselinePing, icon: const Icon(Icons.save)),
          ),
        ),
        const SizedBox(height: 8),
        Row(children: [
          Expanded(child: Text('Сохранённый baseline: ${_baselineGamePing == null ? 'не задан' : '$_baselineGamePing мс'}',
            style: const TextStyle(color: Colors.white70))),
          TextButton(onPressed: _recordBaselinePing, child: const Text('Сохранить')),
        ]),
        const SizedBox(height: 8),
        TextField(
          controller: _candidatePingController,
          keyboardType: TextInputType.number,
          decoration: const InputDecoration(
            labelText: 'Текущий ping в игре, мс',
            hintText: 'После подключения кандидата',
            border: OutlineInputBorder(),
          ),
        ),
        const SizedBox(height: 10),
        SizedBox(width: double.infinity, child: FilledButton.icon(
          onPressed: _busy || _isPinned ? null : _compareAndPin,
          icon: Icon(_isPinned ? Icons.push_pin : Icons.compare_arrows),
          label: Text(_isPinned ? 'ЗАКРЕПЛЕНО' : 'СРАВНИТЬ МАРШРУТ'),
        )),
        if (_isPinned)
          Align(alignment: Alignment.centerRight, child: TextButton(onPressed: _unpin, child: const Text('Снять закрепление'))),
        const SizedBox(height: 4),
        const Text('Автоматическое чтение цифры ping из игрового HUD Android не предоставляет само по себе. Здесь сравнивается значение, которое ты вводишь из игры; без него приложение не притворяется, что знает игровой ping.',
          style: TextStyle(color: Colors.white38, fontSize: 11)),
      ]),
    ),
  );

  String _formatBytes(num bytes) {
    if (bytes < 1024) return '${bytes.toStringAsFixed(0)} B';
    if (bytes < 1024 * 1024) return '${(bytes / 1024).toStringAsFixed(1)} KB';
    if (bytes < 1024 * 1024 * 1024) return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB';
    return '${(bytes / (1024 * 1024 * 1024)).toStringAsFixed(2)} GB';
  }
}

extension _FirstOrNull<T> on Iterable<T> {
  T? get firstOrNull {
    final iterator = this.iterator;
    return iterator.moveNext() ? iterator.current : null;
  }
}
