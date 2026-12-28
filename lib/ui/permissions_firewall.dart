import 'package:flutter/material.dart';
import 'package:flutter/foundation.dart' show kIsWeb;
import 'package:google_fonts/google_fonts.dart';
import 'package:permission_handler/permission_handler.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:flutter_tts/flutter_tts.dart';
import 'package:speech_to_text/speech_to_text.dart';
import '../core/theme.dart';
import '../services/telecom_service.dart';
import 'dashboard_screen.dart';

class PermissionsFirewall extends StatefulWidget {
  final bool isRevisit;

  const PermissionsFirewall({super.key, this.isRevisit = false});

  @override
  State<PermissionsFirewall> createState() => _PermissionsFirewallState();
}

class _PermissionsFirewallState extends State<PermissionsFirewall>
    with WidgetsBindingObserver {
  bool _micGranted = false;
  bool _contactsGranted = false;
  bool _alarmsGranted = false;
  bool _notificationGranted = false;
  bool _fullScreenIntentGranted = true;
  bool _telecomSupported = true;
  bool _telecomEnabled = false;
  bool _batteryBypassGranted = false;

  // Voice Engine States
  bool _ttsAvailable = false;
  bool _sttAvailable = false;

  DeviceDiagnostics _diagnostics = DeviceDiagnostics.fallback();
  String? _telecomHint;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _checkPermissions();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _checkPermissions();
    }
  }

  Future<void> _checkPermissions() async {
    if (kIsWeb) {
      if (mounted) {
        setState(() {
          _micGranted = true;
          _contactsGranted = true;
          _alarmsGranted = true;
          _notificationGranted = true;
          _fullScreenIntentGranted = true;
          _telecomSupported = true;
          _telecomEnabled = true;
          _batteryBypassGranted = true;
          _ttsAvailable = true;
          _sttAvailable = true;
        });
        if (!widget.isRevisit) {
          final prefs = await SharedPreferences.getInstance();
          await prefs.setBool('firewall_setup_completed', true);
          _completeSetup();
        }
      }
      return;
    }

    final diagnostics = await TelecomService.getDeviceDiagnostics();
    final mic = await Permission.microphone.isGranted;
    final contacts = await Permission.contacts.isGranted;

    // On Android < 12 (API < 31) exact alarms are implicitly allowed.
    // On Android 12+ prefer the native AlarmManager check so USE_EXACT_ALARM
    // and OEM differences are reflected accurately.
    final alarms = diagnostics.sdkInt > 0 && diagnostics.sdkInt < 31
        ? true
        : (diagnostics.canScheduleExactAlarms ||
            await Permission.scheduleExactAlarm.isGranted);

    // On Android < 13 (API < 33) notification permission is controlled via
    // NotificationManager.areNotificationsEnabled() rather than POST_NOTIFICATIONS.
    final notification = diagnostics.sdkInt > 0 && diagnostics.sdkInt < 33
        ? diagnostics.areNotificationsEnabled
        : (diagnostics.areNotificationsEnabled ||
            await Permission.notification.isGranted);

    final battery = await Permission.ignoreBatteryOptimizations.isGranted;

    // Check TTS Engine
    bool hasTTS = false;
    try {
      final tts = FlutterTts();
      final engines = await tts.getEngines;
      hasTTS = engines != null && engines.isNotEmpty;
    } catch (_) {
      hasTTS = false;
    }

    // Check STT Engine (Only checks if Mic is granted to avoid premature prompts)
    bool hasSTT = false;
    if (mic) {
      try {
        final stt = SpeechToText();
        hasSTT = await stt.initialize(onError: (_) {}, onStatus: (_) {});
      } catch (_) {
        hasSTT = false;
      }
    }

    if (mounted) {
      setState(() {
        _diagnostics = diagnostics;
        _micGranted = mic;
        _contactsGranted = contacts;
        _alarmsGranted = alarms;
        _notificationGranted = notification;
        _fullScreenIntentGranted = diagnostics.canUseFullScreenIntent;
        _telecomSupported = diagnostics.hasTelecomFeature;
        _telecomEnabled = diagnostics.isPhoneAccountEnabled;
        _batteryBypassGranted = battery;
        _ttsAvailable = hasTTS;
        _sttAvailable = hasSTT;
        if (_telecomEnabled) {
          _telecomHint = null;
        }
      });

      if (_allClear && !widget.isRevisit) {
        final prefs = await SharedPreferences.getInstance();
        await prefs.setBool('firewall_setup_completed', true);
      }
    }
  }

  bool get _coreReady => _alarmsGranted && _notificationGranted;

  bool get _allClear =>
      _micGranted &&
      _contactsGranted &&
      _alarmsGranted &&
      _notificationGranted &&
      _fullScreenIntentGranted &&
      (!_telecomSupported || _telecomEnabled) &&
      _batteryBypassGranted &&
      _ttsAvailable &&
      _sttAvailable;

  Future<void> _openTelecomSettings() async {
    final target = await TelecomService.openTelecomSettings();
    if (!mounted) return;

    String hint;
    switch (target) {
      case 'all_accounts':
        hint =
            'Turn on "Carpe Diem" on the screen that opened, then return here.';
        break;
      case 'change_phone_accounts':
      case 'phone_settings':
        hint =
            'Tap "All calling accounts" (or "Calling accounts") and turn on "Carpe Diem".';
        break;
      case 'app_settings':
        hint =
            '${_diagnostics.displayOem} did not expose Calling Accounts directly. '
            'You can continue using the Built-in Call Screen instead.';
        break;
      default:
        hint =
            'Could not open Calling Accounts on ${_diagnostics.displayOem}. '
            'The Built-in Call Screen will handle incoming reminders automatically.';
    }

    setState(() => _telecomHint = hint);
    await _checkPermissions();
  }

  Future<void> _openAutoStartSettings() async {
    final target = await TelecomService.openAutoStartSettings();
    if (!mounted) return;
    if (target == 'battery_settings' || target == 'app_settings') {
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            'Set battery usage to Unrestricted / Allow background activity on ${_diagnostics.displayOem}.',
          ),
        ),
      );
    }
  }

  Future<void> _completeSetup() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool('firewall_setup_completed', true);
    if (!mounted) return;
    if (widget.isRevisit) {
      Navigator.pop(context);
    } else {
      Navigator.pushReplacement(
        context,
        MaterialPageRoute(builder: (_) => const DashboardScreen()),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    final oemName = _diagnostics.displayOem;
    final showFullScreenRow =
        _diagnostics.sdkInt >= 34 || !_fullScreenIntentGranted;
    final telecomSubtitle = _telecomEnabled
        ? 'Native dialer calls enabled on $oemName.'
        : _telecomSupported
            ? (_telecomHint ?? _diagnostics.callingAccountsGuidance)
            : 'Native Calling Accounts is unavailable on this device. '
                'Carpe Diem will use its Built-in Call Screen automatically.';

    return Scaffold(
      backgroundColor: AppColors.background,
      appBar: widget.isRevisit
          ? AppBar(
              backgroundColor: AppColors.background,
              elevation: 0,
              iconTheme: const IconThemeData(color: AppColors.text),
              title: Text(
                'System & Call Setup',
                style: GoogleFonts.outfit(
                  color: AppColors.text,
                  fontSize: 20,
                  fontWeight: FontWeight.bold,
                ),
              ),
            )
          : null,
      body: SafeArea(
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 24.0, vertical: 24.0),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              if (!widget.isRevisit) ...[
                Text(
                  'System Setup',
                  style: GoogleFonts.outfit(
                    fontSize: 32,
                    fontWeight: FontWeight.bold,
                    color: AppColors.text,
                  ),
                ),
                const SizedBox(height: 8),
              ],
              Text(
                'Grant the permissions below so Carpe Diem can ring and speak reliably on $oemName.',
                style: GoogleFonts.inter(
                  fontSize: 14,
                  color: AppColors.textSecondary,
                ),
              ),
              const SizedBox(height: 20),
              Expanded(
                child: ListView(
                  children: [
                    _buildRow(
                      'Microphone & Contacts',
                      _micGranted && _contactsGranted,
                      () async {
                        await [Permission.microphone, Permission.contacts]
                            .request();
                        _checkPermissions();
                      },
                      subtitle:
                          'Needed for voice commands and picking Caller ID contacts.',
                    ),
                    _buildRow(
                      'Exact Alarms (Wake Lock)',
                      _alarmsGranted,
                      () async {
                        await Permission.scheduleExactAlarm.request();
                        _checkPermissions();
                      },
                      subtitle: 'Required so reminder calls ring on time.',
                    ),
                    _buildRow(
                      'Notifications',
                      _notificationGranted,
                      () async {
                        await Permission.notification.request();
                        _checkPermissions();
                      },
                      icon: Icons.notifications_active_outlined,
                      subtitle:
                          'Required for incoming call alerts and task reminders.',
                    ),
                    if (showFullScreenRow)
                      _buildRow(
                        'Full-Screen Call Alerts',
                        _fullScreenIntentGranted,
                        () async {
                          await TelecomService.openFullScreenIntentSettings();
                          _checkPermissions();
                        },
                        subtitle:
                            'Allows the Built-in Call Screen to wake your lock screen on Android 14+.',
                      ),
                    _buildRow(
                      'Telecom Calling Account (Optional)',
                      _telecomEnabled || !_telecomSupported,
                      _openTelecomSettings,
                      icon: _telecomEnabled
                          ? Icons.check_circle_rounded
                          : Icons.phone_in_talk_outlined,
                      subtitle: telecomSubtitle,
                      actionLabel: 'OPEN',
                    ),
                    _buildRow(
                      'Disable Battery Restrictions',
                      _batteryBypassGranted,
                      () async {
                        await Permission.ignoreBatteryOptimizations.request();
                        _checkPermissions();
                      },
                      subtitle:
                          'Required so $oemName doesn\'t kill scheduled alarms.',
                    ),

                    // Voice Engines Check
                    _buildRow(
                      'Speech-to-Text Engine',
                      _sttAvailable,
                      TelecomService.openPlayStoreForSpeechServices,
                      subtitle:
                          'Required for voice transcriptions. Install Google Speech Services or an OEM engine.',
                    ),
                    _buildRow(
                      'Text-to-Speech Engine',
                      _ttsAvailable,
                      TelecomService.openTTSSettings,
                      subtitle:
                          'Required to read tasks aloud during a call.',
                    ),

                    // OEM Custom Autostart Bypass
                    Container(
                      margin: const EdgeInsets.only(bottom: 16),
                      padding: const EdgeInsets.all(16),
                      decoration: BoxDecoration(
                        color: AppColors.surface,
                        borderRadius: BorderRadius.circular(16),
                        border: Border.all(color: AppColors.divider),
                      ),
                      child: Row(
                        children: [
                          const Icon(
                            Icons.rocket_launch_rounded,
                            color: AppColors.warning,
                            size: 24,
                          ),
                          const SizedBox(width: 16),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  _diagnostics.autoStartLabel,
                                  style: GoogleFonts.inter(
                                    fontSize: 15,
                                    fontWeight: FontWeight.w600,
                                    color: AppColors.text,
                                  ),
                                ),
                                const SizedBox(height: 2),
                                Text(
                                  _diagnostics.autoStartGuidance,
                                  style: GoogleFonts.inter(
                                    fontSize: 12,
                                    color: AppColors.textSecondary,
                                  ),
                                ),
                              ],
                            ),
                          ),
                          TextButton(
                            onPressed: _openAutoStartSettings,
                            child: Text(
                              'OPEN',
                              style: GoogleFonts.inter(
                                fontWeight: FontWeight.bold,
                                color: AppColors.accent,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 12),
              SizedBox(
                width: double.infinity,
                height: 54,
                child: ElevatedButton(
                  style: ElevatedButton.styleFrom(
                    backgroundColor:
                        _allClear ? AppColors.accent : AppColors.surfaceVariant,
                    shape: RoundedRectangleBorder(
                      borderRadius: BorderRadius.circular(16),
                    ),
                  ),
                  onPressed: _allClear ? _completeSetup : null,
                  child: Text(
                    widget.isRevisit ? 'Done' : 'Get Started',
                    style: GoogleFonts.inter(
                      fontSize: 16,
                      fontWeight: FontWeight.bold,
                      color: _allClear ? Colors.white : AppColors.textMuted,
                    ),
                  ),
                ),
              ),
              if (!_allClear && (_coreReady || widget.isRevisit)) ...[
                const SizedBox(height: 10),
                SizedBox(
                  width: double.infinity,
                  height: 46,
                  child: OutlinedButton(
                    style: OutlinedButton.styleFrom(
                      side: const BorderSide(color: AppColors.accent),
                      shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(14),
                      ),
                    ),
                    onPressed: _completeSetup,
                    child: Text(
                      widget.isRevisit
                          ? 'Back to Settings'
                          : (!_telecomEnabled
                              ? 'Continue with Built-in Call Screen'
                              : 'Continue to App'),
                      style: GoogleFonts.inter(
                        fontSize: 14,
                        fontWeight: FontWeight.w600,
                        color: AppColors.accent,
                      ),
                    ),
                  ),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildRow(
    String title,
    bool isMet,
    VoidCallback onFix, {
    IconData? icon,
    String? subtitle,
    String actionLabel = 'FIX',
  }) {
    return Container(
      margin: const EdgeInsets.only(bottom: 16),
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: AppColors.surface,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(
          color: isMet ? AppColors.success.withAlpha(50) : AppColors.divider,
        ),
      ),
      child: Row(
        children: [
          Icon(
            icon ??
                (isMet
                    ? Icons.check_circle_rounded
                    : Icons.radio_button_unchecked),
            color: isMet ? AppColors.success : AppColors.textMuted,
            size: 24,
          ),
          const SizedBox(width: 16),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  title,
                  style: GoogleFonts.inter(
                    fontSize: 15,
                    fontWeight: FontWeight.w600,
                    color: AppColors.text,
                  ),
                ),
                if (subtitle != null) ...[
                  const SizedBox(height: 2),
                  Text(
                    subtitle,
                    style: GoogleFonts.inter(
                      fontSize: 12,
                      color: AppColors.textSecondary,
                    ),
                  ),
                ],
              ],
            ),
          ),
          if (!isMet)
            TextButton(
              onPressed: onFix,
              child: Text(
                actionLabel,
                style: GoogleFonts.inter(
                  fontWeight: FontWeight.bold,
                  color: actionLabel == 'OPEN'
                      ? AppColors.accent
                      : AppColors.error,
                ),
              ),
            ),
        ],
      ),
    );
  }
}
