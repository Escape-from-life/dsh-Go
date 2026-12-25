// Per-model request timeout shared by custom provider models and catalog
// modelOverrides. The stored engine fields are milliseconds; the UI edits
// seconds, keeping a blank field as "use the channel default".

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../l10n/l10n.dart';
import 'provider_widgets.dart';

/// The engine's largest timer delay, in milliseconds.
const maxModelRequestTimeoutMs = 2147483647;

int? parseModelTimeoutMs(String raw) {
  final text = raw.trim();
  if (text.isEmpty) return null;
  final seconds = double.tryParse(text);
  if (seconds == null || !seconds.isFinite || seconds <= 0) return null;
  final milliseconds = (seconds * 1000).round();
  if (milliseconds <= 0 || milliseconds > maxModelRequestTimeoutMs) return null;
  return milliseconds;
}

String? modelTimeoutError(String raw) {
  if (raw.trim().isEmpty) return null;
  return parseModelTimeoutMs(raw) == null ? appL10n.engineModelRequestTimeoutInvalid : null;
}

String formatModelTimeoutSeconds(int? milliseconds) {
  if (milliseconds == null) return '';
  if (milliseconds % 1000 == 0) return '${milliseconds ~/ 1000}';
  return (milliseconds / 1000).toStringAsFixed(3).replaceFirst(RegExp(r'0+$'), '').replaceFirst(RegExp(r'\.$'), '');
}

class ModelTimeoutField extends StatelessWidget {
  const ModelTimeoutField({
    super.key,
    required this.controller,
    required this.error,
    required this.onChanged,
    this.enabled = true,
    this.onSubmitted,
    this.fieldKey,
  });

  final TextEditingController controller;
  final String? error;
  final ValueChanged<String> onChanged;
  final ValueChanged<String>? onSubmitted;
  final bool enabled;
  final Key? fieldKey;

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    return FormFieldBlock(
      label: l10n.engineModelRequestTimeout,
      helper: l10n.engineModelRequestTimeoutHint,
      error: error,
      child: TextField(
        key: fieldKey,
        controller: controller,
        enabled: enabled,
        autocorrect: false,
        enableSuggestions: false,
        keyboardType: const TextInputType.numberWithOptions(decimal: true),
        textInputAction: TextInputAction.done,
        onChanged: onChanged,
        onSubmitted: onSubmitted,
        inputFormatters: [FilteringTextInputFormatter.allow(RegExp(r'[0-9.]')), LengthLimitingTextInputFormatter(12)],
        decoration: InputDecoration(
          hintText: l10n.commonDefault,
          error: error == null ? null : const SizedBox.shrink(),
        ),
      ),
    );
  }
}
