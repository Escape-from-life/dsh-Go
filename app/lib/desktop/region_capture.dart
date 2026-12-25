// Screen-region capture used by the composers' attachment menu.
//
// Windows draws its own frozen-desktop selection overlay in the runner and
// returns PNG bytes over `dsh/desktop`. macOS delegates the selection UI to the
// system `screencapture` tool and reads the PNG it writes to a temporary file.
// Android asks MediaProjection for one frame over `dsh/region-capture`, then
// shows the same frozen-frame region selector in a native Activity.

import 'dart:io';

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import 'platform.dart';
import 'runner_channel.dart';

enum RegionCaptureError { unavailable, permissionDenied, busy, failed }

class RegionCaptureException implements Exception {
  const RegionCaptureException(this.error, {this.cause});

  final RegionCaptureError error;
  final Object? cause;

  @override
  String toString() => 'RegionCaptureException(${error.name}${cause == null ? '' : ': $cause'})';
}

abstract interface class RegionCapture {
  bool get supported;

  /// Returns PNG bytes for the selected region, or null when the user cancels.
  Future<Uint8List?> capture({String? hint});
}

typedef ProcessRunner = Future<ProcessResult> Function(String executable, List<String> arguments);
typedef TempDirectoryFactory = Future<Directory> Function(String prefix);

Future<ProcessResult> _defaultRunProcess(String executable, List<String> arguments) =>
    Process.run(executable, arguments);

Future<Directory> _defaultCreateTempDirectory(String prefix) => Directory.systemTemp.createTemp(prefix);

bool get _defaultSupported {
  if (Platform.isAndroid) return !isDesktop;
  if (Platform.isWindows || Platform.isMacOS) return isDesktop;
  return false;
}

class RunnerRegionCapture implements RegionCapture {
  RunnerRegionCapture({
    MethodChannel? channel,
    bool? supported,
    bool? useScreencapture,
    bool? useAndroid,
    ProcessRunner? runProcess,
    TempDirectoryFactory? createTempDirectory,
  }) : _channelOverride = channel,
       _supported = supported ?? _defaultSupported,
       _useScreencapture = useScreencapture ?? Platform.isMacOS,
       _useAndroid = useAndroid ?? Platform.isAndroid,
       _runProcess = runProcess ?? _defaultRunProcess,
       _createTempDirectory = createTempDirectory ?? _defaultCreateTempDirectory;

  final MethodChannel? _channelOverride;
  final bool _supported;
  final bool _useScreencapture;
  final bool _useAndroid;
  final ProcessRunner _runProcess;
  final TempDirectoryFactory _createTempDirectory;

  @override
  bool get supported => _supported;

  @override
  Future<Uint8List?> capture({String? hint}) async {
    if (!_supported) throw const RegionCaptureException(RegionCaptureError.unavailable);
    if (_useScreencapture) return _captureWithSystemTool();
    try {
      final channel = _channelOverride ?? (_useAndroid ? const MethodChannel('dsh/region-capture') : runnerChannel);
      final bytes = await channel.invokeMethod<Uint8List>('captureRegion', {
        if (hint != null && hint.isNotEmpty) 'hint': hint,
      });
      return bytes == null || bytes.isEmpty ? null : bytes;
    } on MissingPluginException catch (e) {
      throw RegionCaptureException(RegionCaptureError.unavailable, cause: e);
    } on PlatformException catch (e) {
      throw RegionCaptureException(switch (e.code) {
        'permission_denied' => RegionCaptureError.permissionDenied,
        'unavailable' || 'not_implemented' => RegionCaptureError.unavailable,
        'busy' => RegionCaptureError.busy,
        _ => RegionCaptureError.failed,
      }, cause: e);
    }
  }

  /// `screencapture -i` owns the native crosshair/window-selection UI. Esc or
  /// right-click ends it without writing [output]; permission failures arrive
  /// on stderr and must not be mistaken for a cancel.
  Future<Uint8List?> _captureWithSystemTool() async {
    Directory? temp;
    try {
      temp = await _createTempDirectory('dsh-region-capture-');
      final output = '${temp.path}${Platform.pathSeparator}region.png';
      final result = await _runProcess('/usr/sbin/screencapture', ['-i', '-x', '-t', 'png', output]);
      final file = File(output);
      if (!await file.exists()) {
        final error = '${result.stderr}\n${result.stdout}'.trim();
        if (result.exitCode == 0 || error.isEmpty) return null;
        final lower = error.toLowerCase();
        if (lower.contains('not authorized') ||
            lower.contains('not permitted') ||
            lower.contains('permission') ||
            lower.contains('screen recording') ||
            lower.contains('could not create image')) {
          throw RegionCaptureException(RegionCaptureError.permissionDenied, cause: error);
        }
        throw RegionCaptureException(RegionCaptureError.failed, cause: error);
      }
      if (result.exitCode != 0) {
        throw RegionCaptureException(RegionCaptureError.failed, cause: '${result.stderr}\n${result.stdout}'.trim());
      }
      final bytes = await file.readAsBytes();
      return bytes.isEmpty ? null : bytes;
    } on RegionCaptureException {
      rethrow;
    } catch (e) {
      throw RegionCaptureException(RegionCaptureError.failed, cause: e);
    } finally {
      if (temp != null) {
        try {
          await temp.delete(recursive: true);
        } catch (_) {
          // A failed cleanup must not discard a capture already in hand.
        }
      }
    }
  }
}

final regionCaptureProvider = Provider<RegionCapture>((ref) => RunnerRegionCapture());
