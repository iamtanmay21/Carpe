import 'package:flutter/services.dart';
import 'package:flutter/foundation.dart';
import '../data/models/task.dart';
import 'notification_service.dart';

class DeviceDiagnostics {
  final String manufacturer;
  final String brand;
  final String model;
  final int sdkInt;
  final String displayOem;
  final bool hasTelecomFeature;
  final bool isPhoneAccountRegistered;
  final bool isPhoneAccountEnabled;
  final bool canScheduleExactAlarms;
  final bool areNotificationsEnabled;
  final bool canUseFullScreenIntent;
  final bool hasDedicatedAutoStart;
  final String callingAccountsGuidance;
  final String autoStartLabel;
  final String autoStartGuidance;

  const DeviceDiagnostics({
    required this.manufacturer,
    required this.brand,
    required this.model,
    required this.sdkInt,
    required this.displayOem,
    required this.hasTelecomFeature,
    required this.isPhoneAccountRegistered,
    required this.isPhoneAccountEnabled,
    required this.canScheduleExactAlarms,
    required this.areNotificationsEnabled,
    required this.canUseFullScreenIntent,
    required this.hasDedicatedAutoStart,
    required this.callingAccountsGuidance,
    required this.autoStartLabel,
    required this.autoStartGuidance,
  });

  factory DeviceDiagnostics.fallback() => const DeviceDiagnostics(
        manufacturer: 'Android',
        brand: 'Android',
        model: '',
        sdkInt: 0,
        displayOem: 'Android',
        hasTelecomFeature: false,
        isPhoneAccountRegistered: false,
        isPhoneAccountEnabled: false,
        canScheduleExactAlarms: false,
        areNotificationsEnabled: false,
        canUseFullScreenIntent: true,
        hasDedicatedAutoStart: false,
        callingAccountsGuidance:
            'Enable "Carpe Diem" in Calling Accounts (or "All calling accounts"). '
            'If unavailable on your device, the Built-in Call Screen works automatically.',
        autoStartLabel: 'Background Activity',
        autoStartGuidance:
            'Required so your phone lets scheduled alarms ring after idle or reboot.',
      );

  factory DeviceDiagnostics.fromMap(Map<Object?, Object?> map) {
    final fallback = DeviceDiagnostics.fallback();
    return DeviceDiagnostics(
      manufacturer: map['manufacturer'] as String? ?? fallback.manufacturer,
      brand: map['brand'] as String? ?? fallback.brand,
      model: map['model'] as String? ?? fallback.model,
      sdkInt: (map['sdkInt'] as num?)?.toInt() ?? fallback.sdkInt,
      displayOem: map['displayOem'] as String? ?? fallback.displayOem,
      hasTelecomFeature:
          map['hasTelecomFeature'] as bool? ?? fallback.hasTelecomFeature,
      isPhoneAccountRegistered: map['isPhoneAccountRegistered'] as bool? ??
          fallback.isPhoneAccountRegistered,
      isPhoneAccountEnabled: map['isPhoneAccountEnabled'] as bool? ??
          fallback.isPhoneAccountEnabled,
      canScheduleExactAlarms: map['canScheduleExactAlarms'] as bool? ??
          fallback.canScheduleExactAlarms,
      areNotificationsEnabled: map['areNotificationsEnabled'] as bool? ??
          fallback.areNotificationsEnabled,
      canUseFullScreenIntent: map['canUseFullScreenIntent'] as bool? ??
          fallback.canUseFullScreenIntent,
      hasDedicatedAutoStart: map['hasDedicatedAutoStart'] as bool? ??
          fallback.hasDedicatedAutoStart,
      callingAccountsGuidance: map['callingAccountsGuidance'] as String? ??
          fallback.callingAccountsGuidance,
      autoStartLabel: map['autoStartLabel'] as String? ?? fallback.autoStartLabel,
      autoStartGuidance:
          map['autoStartGuidance'] as String? ?? fallback.autoStartGuidance,
    );
  }
}

class TelecomService {
  static const MethodChannel _channel = MethodChannel('com.local.carpe/telecom');

  static Future<void> scheduleNativeAlarm(Task task) async {
    // Only schedule a local notification for past-due or non-priority tasks.
    if (task.dueDateTime.isBefore(DateTime.now()) || task.isNonPriority) {
      await NotificationService.scheduleTaskReminder(task);
      return;
    }

    // Priority tasks use the native call alarm without a local notification.
    if (kIsWeb) return;
    try {
      await _channel.invokeMethod('scheduleAlarm', {
        'id': task.id,
        'name': task.contactName ?? task.title,
        'number': task.contactNumber ?? 'Carpe Diem',
        'audioPath': task.audioPath,
        'timestamp': task.dueTimestamp,
      });
    } on PlatformException catch (e) {
      debugPrint("Failed to schedule alarm: '${e.message}'.");
    }
  }

  static Future<void> cancelNativeAlarm(String taskId) async {
    if (kIsWeb) return;
    try {
      await _channel.invokeMethod('cancelAlarm', {'id': taskId});
    } on PlatformException catch (e) {
      debugPrint("Failed to cancel alarm: '${e.message}'.");
    }
  }

  static Future<void> triggerCall(Task task) async {
    if (kIsWeb) return;
    try {
      await _channel.invokeMethod('triggerCall', {
        'id': task.id,
        'name': task.contactName ?? task.title,
        'number': task.contactNumber ?? 'Carpe Diem',
        'audioPath': task.audioPath,
      });
    } on PlatformException catch (e) {
      debugPrint("Failed to trigger call: '${e.message}'.");
    }
  }

  static Future<bool> isPhoneAccountEnabled() async {
    if (kIsWeb) return true;
    try {
      final result = await _channel.invokeMethod('isPhoneAccountEnabled');
      return result == true;
    } catch (_) {
      return false;
    }
  }

  static Future<DeviceDiagnostics> getDeviceDiagnostics() async {
    if (kIsWeb) {
      return const DeviceDiagnostics(
        manufacturer: 'Web',
        brand: 'Web',
        model: 'Browser',
        sdkInt: 0,
        displayOem: 'Web',
        hasTelecomFeature: true,
        isPhoneAccountRegistered: true,
        isPhoneAccountEnabled: true,
        canScheduleExactAlarms: true,
        areNotificationsEnabled: true,
        canUseFullScreenIntent: true,
        hasDedicatedAutoStart: false,
        callingAccountsGuidance: '',
        autoStartLabel: 'Background Activity',
        autoStartGuidance: '',
      );
    }
    try {
      final raw = await _channel.invokeMethod<Map<Object?, Object?>>(
        'getDeviceDiagnostics',
      );
      if (raw != null) {
        return DeviceDiagnostics.fromMap(raw);
      }
    } catch (e) {
      debugPrint("Failed to get device diagnostics: '$e'.");
    }
    return DeviceDiagnostics.fallback();
  }

  static Future<String> openTelecomSettings() async {
    if (kIsWeb) return 'web';
    try {
      final result = await _channel.invokeMethod<Object?>('openTelecomSettings');
      return result is String ? result : 'unknown';
    } catch (_) {
      return 'failed';
    }
  }

  static Future<String> openAutoStartSettings() async {
    if (kIsWeb) return 'web';
    try {
      final result = await _channel.invokeMethod<Object?>('openAutoStartSettings');
      return result is String ? result : 'unknown';
    } catch (_) {
      return 'failed';
    }
  }

  static Future<String> openFullScreenIntentSettings() async {
    if (kIsWeb) return 'web';
    try {
      final result =
          await _channel.invokeMethod<Object?>('openFullScreenIntentSettings');
      return result is String ? result : 'unknown';
    } catch (_) {
      return 'failed';
    }
  }

  static Future<void> openPlayStoreForSpeechServices() async {
    if (kIsWeb) return;
    try {
      await _channel.invokeMethod('openPlayStoreForSpeechServices');
    } catch (_) {}
  }

  static Future<void> openTTSSettings() async {
    if (kIsWeb) return;
    try {
      await _channel.invokeMethod('openTTSSettings');
    } catch (_) {}
  }
}
