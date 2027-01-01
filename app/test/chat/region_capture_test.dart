import 'dart:async';
import 'dart:typed_data';

import 'package:dsh_app/desktop/platform.dart';
import 'package:dsh_app/desktop/region_capture.dart';
import 'package:dsh_app/l10n/l10n.dart';
import 'package:dsh_app/state/attachments.dart';
import 'package:dsh_app/ui/chat/chat_screen.dart';
import 'package:dsh_app/ui/chat/widgets/attachments.dart';
import 'package:dsh_app/ui/chat/widgets/plus_panel.dart';
import 'package:dsh_app/ui/theme/app_icons.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'support/harness.dart';

class _FakeRegionCapture implements RegionCapture {
  _FakeRegionCapture({this.supported = true, Future<Uint8List?> Function()? onCapture})
    : _onCapture = onCapture ?? (() async => null);

  @override
  final bool supported;
  Future<Uint8List?> Function() _onCapture;
  int calls = 0;
  String? hint;

  set onCapture(Future<Uint8List?> Function() next) => _onCapture = next;

  @override
  Future<Uint8List?> capture({String? hint}) {
    calls++;
    this.hint = hint;
    return _onCapture();
  }
}

void _useDesktopView(WidgetTester tester) {
  debugDesktop = true;
  tester.view.devicePixelRatio = 1;
  tester.view.physicalSize = const Size(1000, 700);
  tester.view.padding = FakeViewPadding.zero;
  tester.view.viewPadding = FakeViewPadding.zero;
  addTearDown(() {
    tester.view.reset();
    debugDesktop = false;
  });
}

Future<ChatHarness> _pumpChat(WidgetTester tester, _FakeRegionCapture capture, {bool desktop = true}) async {
  if (desktop) {
    _useDesktopView(tester);
  } else {
    usePhoneView(tester);
    debugDesktop = false;
    addTearDown(() => debugDesktop = false);
  }
  mockClipboard(tester);
  final harness = ChatHarness(session: 's1');
  await tester.pumpWidget(
    testApp(const ChatScreen(), overrides: [...harness.overrides, regionCaptureProvider.overrideWithValue(capture)]),
  );
  await pumpFrames(tester);
  return harness;
}

Future<void> _chooseRegionCapture(WidgetTester tester) async {
  await tester.tap(find.bySemanticsLabel('添加图片或文件'));
  await pumpFrames(tester);
  await tester.tap(find.text('区域截图'));
  await pumpFrames(tester);
}

void main() {
  setUp(() => SharedPreferences.setMockInitialValues({}));

  group('attachment panel', () {
    Future<void> openPanel(
      WidgetTester tester,
      _FakeRegionCapture capture, {
      bool generate = false,
      bool call = false,
    }) async {
      final harness = ChatHarness(newChatCatalogs: true);
      await tester.pumpWidget(
        testApp(
          Scaffold(
            body: Builder(
              builder: (context) => TextButton(
                onPressed: () => showPlusPanel(context, generate: generate, call: call),
                child: const Text('打开'),
              ),
            ),
          ),
          overrides: [...harness.overrides, regionCaptureProvider.overrideWithValue(capture)],
        ),
      );
      await tester.tap(find.text('打开'));
      await pumpFrames(tester);
    }

    testWidgets('desktop offers region capture beside the other attachment sources', (tester) async {
      _useDesktopView(tester);
      await openPanel(tester, _FakeRegionCapture());
      expect(find.text('相册'), findsOneWidget);
      expect(find.text('文件'), findsOneWidget);
      expect(find.text('区域截图'), findsOneWidget);
      expect(find.byIcon(AppIcons.regionCapture), findsOneWidget);
    });

    testWidgets('hides region capture when the runner cannot capture', (tester) async {
      _useDesktopView(tester);
      await openPanel(tester, _FakeRegionCapture(supported: false));
      expect(find.text('区域截图'), findsNothing);
    });

    testWidgets('phone layout offers region capture beside camera and files', (tester) async {
      usePhoneView(tester);
      await openPanel(tester, _FakeRegionCapture());
      expect(find.text('相册'), findsOneWidget);
      expect(find.text('拍照'), findsOneWidget);
      expect(find.text('文件'), findsOneWidget);
      expect(find.text('区域截图'), findsOneWidget);
    });

    testWidgets('six attachment tiles wrap into two rows without overflow', (tester) async {
      usePhoneView(tester);
      await openPanel(tester, _FakeRegionCapture(), generate: true, call: true);
      for (final label in ['相册', '拍照', '文件', '区域截图', '生成', '语音通话']) {
        expect(find.text(label), findsOneWidget);
      }
      expect(tester.takeException(), isNull);
      final region = tester.getRect(find.widgetWithText(PlusTile, '区域截图'));
      final gallery = tester.getRect(find.widgetWithText(PlusTile, '相册'));
      final generate = tester.getRect(find.widgetWithText(PlusTile, '生成'));
      expect(region.center.dy, gallery.center.dy);
      expect(generate.center.dy, greaterThan(gallery.center.dy));
    });
  });

  group('composer draft', () {
    testWidgets('a selected region waits in the tray and sends as an inline image', (tester) async {
      final bytes = Uint8List.fromList(tinyPng);
      final pending = Completer<Uint8List?>();
      final capture = _FakeRegionCapture(onCapture: () => pending.future);
      final harness = await _pumpChat(tester, capture);

      await _chooseRegionCapture(tester);
      expect(capture.calls, 1);
      expect(capture.hint, appL10n.chatRegionCaptureHint);
      expect(find.byType(ComposerTray), findsNothing);

      pending.complete(bytes);
      await pumpFrames(tester);
      expect(find.byType(ComposerTray), findsOneWidget);
      expect(find.bySemanticsLabel('移除「截图.png」'), findsOneWidget);
      expect(find.text('截图.png'), findsNothing, reason: 'images are shown as thumbnails, not file rows');

      await tester.tap(find.byIcon(AppIcons.send));
      await pumpFrames(tester);
      final controller = harness.controllers['s1']!;
      expect(controller.sent, ['']);
      final sent = controller.sentAttachments.single.single;
      expect(sent.name, '截图.png');
      expect(sent.mediaType, 'image/png');
      expect(sent.bytes, bytes);
      expect(find.byType(ComposerTray), findsNothing);
    });

    testWidgets('cancelling leaves the draft untouched', (tester) async {
      final capture = _FakeRegionCapture();
      await _pumpChat(tester, capture);
      await _chooseRegionCapture(tester);
      expect(capture.calls, 1);
      expect(find.byType(ComposerTray), findsNothing);
      expect(find.byType(SnackBar), findsNothing);
    });

    testWidgets('permission failures show their localized message', (tester) async {
      final capture = _FakeRegionCapture(
        onCapture: () async => throw const RegionCaptureException(RegionCaptureError.permissionDenied),
      );
      await _pumpChat(tester, capture);
      await _chooseRegionCapture(tester);
      expect(find.text('无法截图，请在系统设置中允许屏幕录制'), findsOneWidget);
      expect(find.byType(ComposerTray), findsNothing);
    });

    testWidgets('capture failures show their localized message', (tester) async {
      final capture = _FakeRegionCapture(
        onCapture: () async => throw const RegionCaptureException(RegionCaptureError.failed),
      );
      await _pumpChat(tester, capture);
      await _chooseRegionCapture(tester);
      expect(find.text('截图失败，请重试'), findsOneWidget);
      expect(find.byType(ComposerTray), findsNothing);
    });

    testWidgets('non-image bytes are rejected instead of joining the tray', (tester) async {
      final capture = _FakeRegionCapture(onCapture: () async => Uint8List.fromList([1, 2, 3]));
      await _pumpChat(tester, capture);
      await _chooseRegionCapture(tester);
      expect(find.text('没能读取图片'), findsOneWidget);
      expect(find.byType(ComposerTray), findsNothing);
    });

    testWidgets('mobile composer passes the touch selection hint', (tester) async {
      final capture = _FakeRegionCapture();
      await _pumpChat(tester, capture, desktop: false);
      await _chooseRegionCapture(tester);
      expect(capture.calls, 1);
      expect(capture.hint, '拖拽选择截图区域 · 松开即完成');
    });
  });

  test('screenshotDraft uses the localized PNG name and validates image bytes', () {
    final draft = screenshotDraft(Uint8List.fromList(tinyPng));
    expect(draft, isNotNull);
    expect(draft!.name, '截图.png');
    expect(draft.mediaType, 'image/png');
    expect(screenshotDraft(Uint8List(0)), isNull);
    expect(screenshotDraft(Uint8List.fromList([1, 2, 3])), isNull);
  });
}
