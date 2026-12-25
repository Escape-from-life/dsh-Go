import 'dart:io';

import 'package:dsh_app/desktop/region_capture.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

const _channel = MethodChannel('dsh/desktop-region-capture-test');
const _androidChannel = MethodChannel('dsh/region-capture');
final _png = Uint8List.fromList([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3]);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  tearDown(() {
    messenger.setMockMethodCallHandler(_channel, null);
    messenger.setMockMethodCallHandler(_androidChannel, null);
  });

  group('RunnerRegionCapture native path', () {
    test('unsupported platforms fail before touching the channel', () async {
      var called = false;
      messenger.setMockMethodCallHandler(_channel, (_) async {
        called = true;
        return _png;
      });
      final capture = RunnerRegionCapture(channel: _channel, supported: false, useScreencapture: false);
      await expectLater(
        capture.capture(),
        throwsA(isA<RegionCaptureException>().having((e) => e.error, 'error', RegionCaptureError.unavailable)),
      );
      expect(called, isFalse);
    });

    test('passes the localized hint and returns the selected bytes', () async {
      final calls = <MethodCall>[];
      messenger.setMockMethodCallHandler(_channel, (call) async {
        calls.add(call);
        return _png;
      });
      final capture = RunnerRegionCapture(channel: _channel, supported: true, useScreencapture: false);
      expect(await capture.capture(hint: '拖拽选择'), _png);
      expect(calls.single.method, 'captureRegion');
      expect(calls.single.arguments, {'hint': '拖拽选择'});
    });

    test('null or empty bytes mean the user cancelled', () async {
      messenger.setMockMethodCallHandler(_channel, (_) async => null);
      final capture = RunnerRegionCapture(channel: _channel, supported: true, useScreencapture: false);
      expect(await capture.capture(), isNull);
      messenger.setMockMethodCallHandler(_channel, (_) async => Uint8List(0));
      expect(await capture.capture(), isNull);
    });

    test('Android uses the native dsh/region-capture channel', () async {
      final calls = <MethodCall>[];
      messenger.setMockMethodCallHandler(_androidChannel, (call) async {
        calls.add(call);
        return _png;
      });
      final capture = RunnerRegionCapture(supported: true, useScreencapture: false, useAndroid: true);
      expect(await capture.capture(hint: '拖拽选择截图区域 · 松开即完成'), _png);
      expect(calls.single.method, 'captureRegion');
      expect(calls.single.arguments, {'hint': '拖拽选择截图区域 · 松开即完成'});
    });

    test('maps native error codes and a missing runner', () async {
      final capture = RunnerRegionCapture(channel: _channel, supported: true, useScreencapture: false);
      Future<RegionCaptureError> errorFor(Object error) async {
        messenger.setMockMethodCallHandler(_channel, (_) async => throw error);
        try {
          await capture.capture();
        } on RegionCaptureException catch (e) {
          return e.error;
        }
        fail('capture did not throw');
      }

      expect(await errorFor(PlatformException(code: 'permission_denied')), RegionCaptureError.permissionDenied);
      expect(await errorFor(PlatformException(code: 'busy')), RegionCaptureError.busy);
      expect(await errorFor(PlatformException(code: 'encoding_failed')), RegionCaptureError.failed);
      final absent = RunnerRegionCapture(
        channel: const MethodChannel('dsh/desktop-region-capture-absent'),
        supported: true,
        useScreencapture: false,
      );
      await expectLater(
        absent.capture(),
        throwsA(isA<RegionCaptureException>().having((e) => e.error, 'error', RegionCaptureError.unavailable)),
      );
    });
  });

  group('RunnerRegionCapture macOS path', () {
    late Directory root;

    setUp(() {
      root = Directory.systemTemp.createTempSync('dsh-region-capture-test-');
    });

    tearDown(() {
      if (root.existsSync()) root.deleteSync(recursive: true);
    });

    RunnerRegionCapture captureWith(Future<ProcessResult> Function(String executable, List<String> arguments) run) {
      return RunnerRegionCapture(
        channel: _channel,
        supported: true,
        useScreencapture: true,
        runProcess: run,
        createTempDirectory: (prefix) async {
          final dir = Directory('${root.path}${Platform.pathSeparator}$prefix');
          dir.createSync();
          return dir;
        },
      );
    }

    test('uses the system selector, reads its PNG, and removes the temp directory', () async {
      String? executable;
      var arguments = <String>[];
      final capture = captureWith((exe, args) async {
        executable = exe;
        arguments = args;
        File(args.last).writeAsBytesSync(_png);
        return ProcessResult(0, 0, '', '');
      });
      expect(await capture.capture(), _png);
      expect(executable, '/usr/sbin/screencapture');
      expect(arguments.take(4), ['-i', '-x', '-t', 'png']);
      expect(arguments.last, endsWith('region.png'));
      expect(Directory('${root.path}${Platform.pathSeparator}dsh-region-capture-').existsSync(), isFalse);
    });

    test('no output and no stderr is a cancel', () async {
      final capture = captureWith((_, _) async => ProcessResult(1, 1, '', ''));
      expect(await capture.capture(), isNull);
    });

    test('permission errors are not reported as a cancel', () async {
      final capture = captureWith((_, _) async {
        return ProcessResult(1, 1, '', 'could not create image from display');
      });
      await expectLater(
        capture.capture(),
        throwsA(isA<RegionCaptureException>().having((e) => e.error, 'error', RegionCaptureError.permissionDenied)),
      );
    });

    test('other tool errors surface as failed', () async {
      final capture = captureWith((_, _) async => ProcessResult(1, 1, '', 'unexpected capture failure'));
      await expectLater(
        capture.capture(),
        throwsA(isA<RegionCaptureException>().having((e) => e.error, 'error', RegionCaptureError.failed)),
      );
    });
  });
}
