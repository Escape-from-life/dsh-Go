import 'dart:typed_data';

import 'package:flutter/foundation.dart' show TargetPlatform, defaultTargetPlatform;
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../desktop/platform.dart';
import '../../../desktop/region_capture.dart';
import '../../../l10n/l10n.dart';
import '../../../state/attachments.dart';

/// Captures a screen region into a pending image attachment. Null means the
/// selection was cancelled, failed, or belonged to a draft that has since gone.
Future<DraftAttachment?> captureRegionDraft(
  WidgetRef ref, {
  required bool Function() ownsDraft,
  required void Function(String message) onError,
}) async {
  final Uint8List? bytes;
  try {
    final hint = !isDesktop && defaultTargetPlatform == TargetPlatform.android
        ? appL10n.chatRegionCaptureTouchHint
        : appL10n.chatRegionCaptureHint;
    bytes = await ref.read(regionCaptureProvider).capture(hint: hint);
  } on RegionCaptureException catch (e) {
    if (ownsDraft()) onError(regionCaptureErrorText(e.error));
    return null;
  } catch (_) {
    if (ownsDraft()) onError(appL10n.chatRegionCaptureFailed);
    return null;
  }
  if (!ownsDraft() || bytes == null) return null;
  final draft = screenshotDraft(bytes);
  if (draft == null) {
    onError(appL10n.chatReadImageFailed);
    return null;
  }
  return draft;
}

String regionCaptureErrorText(RegionCaptureError error) => switch (error) {
  RegionCaptureError.permissionDenied => appL10n.chatRegionCapturePermission,
  RegionCaptureError.unavailable => appL10n.chatRegionCaptureUnavailable,
  RegionCaptureError.busy || RegionCaptureError.failed => appL10n.chatRegionCaptureFailed,
};
