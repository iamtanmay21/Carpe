package com.local.carpe.telecom

import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.util.Log
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.Locale

/**
 * Registers the telecom channel with every FlutterEngine.
 *
 * Notification action callbacks run in a headless engine, where an Activity's
 * configureFlutterEngine is never called. A FlutterPlugin is registered by the
 * generated plugin registrant for both UI and headless engines.
 */
class CarpeTelecomPlugin : FlutterPlugin, ActivityAware, MethodChannel.MethodCallHandler {
    private lateinit var applicationContext: Context
    private lateinit var channel: MethodChannel
    private var activity: Activity? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        applicationContext = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, CHANNEL)
        channel.setMethodCallHandler(this)

        ensurePhoneAccountRegistered()
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel.setMethodCallHandler(null)
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivityForConfigChanges() {
        activity = null
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivity() {
        activity = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "scheduleAlarm" -> {
                sendCommand(COMMAND_SCHEDULE, call)
                result.success(true)
            }
            "cancelAlarm" -> {
                sendCommand(COMMAND_CANCEL, call)
                result.success(true)
            }
            "triggerCall" -> {
                sendCommand(COMMAND_TRIGGER, call)
                result.success(true)
            }
            "isPhoneAccountEnabled" -> result.success(isPhoneAccountEnabled())
            "getDeviceDiagnostics" -> result.success(getDeviceDiagnostics())
            "openTelecomSettings" -> result.success(openTelecomSettings())
            "openAutoStartSettings" -> result.success(openAutoStartSettings())
            "openFullScreenIntentSettings" -> result.success(openFullScreenIntentSettings())
            "openPlayStoreForSpeechServices" -> result.success(openPlayStore())
            "openTTSSettings" -> result.success(openTtsSettings())
            else -> result.notImplemented()
        }
    }

    private fun hasTelecomSupport(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val pm = applicationContext.packageManager
        val hasFeature = pm.hasSystemFeature(FEATURE_TELECOM) ||
            pm.hasSystemFeature(FEATURE_CONNECTION_SERVICE)
        val telecomManager = applicationContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
        return telecomManager != null && (hasFeature || telecomManager.defaultDialerPackage != null)
    }

    private fun accountHandle(): PhoneAccountHandle {
        val componentName = ComponentName(
            applicationContext.packageName,
            CONNECTION_SERVICE_CLASS,
        )
        return PhoneAccountHandle(componentName, ACCOUNT_ID)
    }

    private fun isPhoneAccountEnabled(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        if (!hasTelecomSupport()) return false
        val telecomManager = applicationContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            ?: return false
        return try {
            ensurePhoneAccountRegistered()
            val handle = accountHandle()
            val directEnabled = telecomManager.getPhoneAccount(handle)?.isEnabled == true
            if (directEnabled) return true

            // Some OEM builds disagree between getPhoneAccount().isEnabled and
            // callCapablePhoneAccounts; check both safely when permission allows.
            try {
                telecomManager.callCapablePhoneAccounts.any { it == handle }
            } catch (_: SecurityException) {
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query PhoneAccount state: ${e.message}")
            false
        }
    }

    /**
     * This module has its own Gradle namespace, so use the app's concrete
     * ConnectionService class name when creating the PhoneAccountHandle.
     *
     * Avoids re-registering when the account already matches the desired spec,
     * since repeated re-registration can disturb OEM UI state.
     */
    private fun ensurePhoneAccountRegistered(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        if (!hasTelecomSupport()) return false
        val telecomManager = applicationContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            ?: return false
        val handle = accountHandle()

        try {
            val existing = telecomManager.getPhoneAccount(handle)
            if (existing != null &&
                existing.capabilities == DESIRED_CAPABILITIES &&
                existing.supportsUriScheme(PhoneAccount.SCHEME_TEL)
            ) {
                return true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to inspect existing PhoneAccount: ${e.message}")
        }

        // Register with CAPABILITY_CALL_PROVIDER only (not CAPABILITY_CONNECTION_MANAGER,
        // which is reserved for carrier connection managers and causes several OEMs
        // to hide or refuse third-party calling accounts).
        return try {
            val builder = PhoneAccount.builder(handle, ACCOUNT_LABEL)
                .setCapabilities(DESIRED_CAPABILITIES)
                .addSupportedUriScheme(PhoneAccount.SCHEME_TEL)
                .setShortDescription(ACCOUNT_SHORT_DESC)
            val iconRes = applicationContext.applicationInfo.icon
            if (iconRes != 0) {
                builder.setIcon(Icon.createWithResource(applicationContext, iconRes))
            }
            telecomManager.registerPhoneAccount(builder.build())
            true
        } catch (e: Exception) {
            Log.w(TAG, "PhoneAccount registration with icon failed, retrying without icon: ${e.message}")
            try {
                val fallback = PhoneAccount.builder(handle, ACCOUNT_LABEL)
                    .setCapabilities(DESIRED_CAPABILITIES)
                    .addSupportedUriScheme(PhoneAccount.SCHEME_TEL)
                    .setShortDescription(ACCOUNT_SHORT_DESC)
                    .build()
                telecomManager.registerPhoneAccount(fallback)
                true
            } catch (retryError: Exception) {
                Log.w(TAG, "PhoneAccount registration failed: ${retryError.message}")
                false
            }
        }
    }

    private fun getDeviceDiagnostics(): Map<String, Any> {
        val manufacturer = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        val oemKey = "$manufacturer $brand".lowercase(Locale.US)

        val hasTelecom = hasTelecomSupport()
        val accountRegistered = if (hasTelecom) ensurePhoneAccountRegistered() else false
        val accountEnabled = if (hasTelecom) isPhoneAccountEnabled() else false

        val canScheduleExactAlarms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val alarmManager = applicationContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            alarmManager?.canScheduleExactAlarms() == true
        } else {
            true
        }

        val notificationManager =
            applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val areNotificationsEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            notificationManager?.areNotificationsEnabled() ?: true
        } else {
            true
        }
        val canUseFullScreenIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            notificationManager?.canUseFullScreenIntent() ?: true
        } else {
            true
        }

        val displayOem = displayManufacturerName(manufacturer, brand)
        val hasDedicatedAutoStart = autoStartCandidates().any { canResolve(it.intent) }

        return mapOf(
            "manufacturer" to manufacturer,
            "brand" to brand,
            "model" to Build.MODEL.orEmpty(),
            "sdkInt" to Build.VERSION.SDK_INT,
            "displayOem" to displayOem,
            "hasTelecomFeature" to hasTelecom,
            "isPhoneAccountRegistered" to accountRegistered,
            "isPhoneAccountEnabled" to accountEnabled,
            "canScheduleExactAlarms" to canScheduleExactAlarms,
            "areNotificationsEnabled" to areNotificationsEnabled,
            "canUseFullScreenIntent" to canUseFullScreenIntent,
            "hasDedicatedAutoStart" to hasDedicatedAutoStart,
            "callingAccountsGuidance" to callingAccountsGuidance(oemKey, displayOem),
            "autoStartLabel" to autoStartLabel(oemKey, displayOem),
            "autoStartGuidance" to autoStartGuidance(oemKey, displayOem),
        )
    }

    private fun displayManufacturerName(manufacturer: String, brand: String): String {
        val key = "$manufacturer $brand".lowercase(Locale.US)
        return when {
            key.contains("realme") -> "Realme"
            key.contains("oneplus") -> "OnePlus"
            key.contains("oppo") -> "Oppo"
            key.contains("poco") -> "POCO"
            key.contains("redmi") -> "Redmi"
            key.contains("xiaomi") -> "Xiaomi"
            key.contains("iqoo") -> "iQOO"
            key.contains("vivo") -> "Vivo"
            key.contains("honor") -> "Honor"
            key.contains("huawei") -> "Huawei"
            key.contains("samsung") -> "Samsung"
            key.contains("motorola") || key.contains("moto") -> "Motorola"
            key.contains("tecno") -> "Tecno"
            key.contains("infinix") -> "Infinix"
            key.contains("itel") -> "Itel"
            key.contains("asus") -> "Asus"
            key.contains("nothing") -> "Nothing"
            key.contains("google") -> "Pixel"
            key.contains("nokia") || key.contains("hmd") -> "Nokia"
            key.contains("sony") -> "Sony"
            key.contains("lenovo") || key.contains("zuk") -> "Lenovo"
            key.contains("meizu") -> "Meizu"
            manufacturer.isNotBlank() -> manufacturer.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
            }
            else -> "Android"
        }
    }

    private fun callingAccountsGuidance(oemKey: String, displayOem: String): String {
        return when {
            oemKey.contains("realme") || oemKey.contains("oppo") || oemKey.contains("oneplus") ->
                "On $displayOem, tap \"All calling accounts\" (if shown) and turn on \"Carpe Diem\". " +
                    "If $displayOem hides this switch, tap \"Continue with Built-in Call Screen\" below."
            oemKey.contains("google") || oemKey.contains("motorola") || oemKey.contains("honor") ||
                oemKey.contains("nothing") || oemKey.contains("nokia") ->
                "Tap \"All calling accounts\" and switch on \"Carpe Diem\" for native dialer calls. " +
                    "Or use the Built-in Call Screen below."
            oemKey.contains("vivo") || oemKey.contains("iqoo") ->
                "Open \"All calling accounts\" and enable \"Carpe Diem\". " +
                    "If unavailable on $displayOem, the Built-in Call Screen works automatically."
            oemKey.contains("xiaomi") || oemKey.contains("redmi") || oemKey.contains("poco") ||
                oemKey.contains("samsung") ->
                "Enable the \"Carpe Diem\" switch in Calling Accounts for native dialer calls."
            else ->
                "Enable \"Carpe Diem\" under Calling Accounts (or \"All calling accounts\"). " +
                    "If hidden on $displayOem, the Built-in Call Screen works automatically."
        }
    }

    private fun autoStartLabel(oemKey: String, displayOem: String): String {
        return when {
            oemKey.contains("huawei") || oemKey.contains("honor") ->
                "Enable App Launch ($displayOem)"
            oemKey.contains("samsung") ->
                "Never Sleeping Apps ($displayOem)"
            oemKey.contains("xiaomi") || oemKey.contains("redmi") || oemKey.contains("poco") ||
                oemKey.contains("realme") || oemKey.contains("oppo") || oemKey.contains("oneplus") ||
                oemKey.contains("vivo") || oemKey.contains("iqoo") || oemKey.contains("asus") ||
                oemKey.contains("tecno") || oemKey.contains("infinix") || oemKey.contains("itel") ||
                oemKey.contains("lenovo") || oemKey.contains("zuk") || oemKey.contains("meizu") ||
                oemKey.contains("letv") || oemKey.contains("leeco") ->
                "Enable Autostart ($displayOem)"
            else ->
                "Background Activity ($displayOem)"
        }
    }

    private fun autoStartGuidance(oemKey: String, displayOem: String): String {
        return when {
            oemKey.contains("realme") || oemKey.contains("oppo") || oemKey.contains("oneplus") ->
                "Allow Auto-launch and disable battery optimization so $displayOem doesn't silence alarms."
            oemKey.contains("samsung") ->
                "Add Carpe Diem to Unrestricted battery / Never sleeping apps on $displayOem."
            oemKey.contains("huawei") || oemKey.contains("honor") ->
                "Turn off automatic management and enable Auto-launch & Run in background."
            oemKey.contains("vivo") || oemKey.contains("iqoo") ->
                "Allow Autostart and High background power usage so reminders ring on time."
            oemKey.contains("tecno") || oemKey.contains("infinix") || oemKey.contains("itel") ->
                "Enable Auto-start in Phone Master so HiOS/XOS keeps scheduled calls alive."
            else ->
                "Required so $displayOem lets scheduled alarms ring after idle or reboot."
        }
    }

    private fun sendCommand(command: String, call: MethodCall) {
        applicationContext.sendBroadcast(
            Intent(ACTION_TELECOM_COMMAND)
                .setPackage(applicationContext.packageName)
                .putExtra(EXTRA_COMMAND, command)
                .putExtra("id", call.argument<String>("id"))
                .putExtra("name", call.argument<String>("name"))
                .putExtra("number", call.argument<String>("number"))
                .putExtra("audioPath", call.argument<String>("audioPath"))
                .putExtra("timestamp", call.argument<Number>("timestamp")?.toLong()),
        )
    }

    private data class SettingsTarget(
        val key: String,
        val intent: Intent,
    )

    private fun openTelecomSettings(): String {
        ensurePhoneAccountRegistered()

        val targets = listOf(
            // Opens "All calling accounts" directly on Pixel, Realme, Oppo, OnePlus,
            // Motorola, Honor, Samsung, Xiaomi, and Huawei.
            SettingsTarget(
                "all_accounts",
                Intent().setComponent(
                    ComponentName(
                        "com.android.server.telecom",
                        "com.android.server.telecom.settings.EnableAccountPreferenceActivity",
                    ),
                ),
            ),
            // Standard Android action (also covers Android 17+ where the internal
            // EnableAccountPreferenceActivity was removed).
            SettingsTarget(
                "change_phone_accounts",
                Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS),
            ),
            // Stock AOSP Telephony calling accounts screen.
            SettingsTarget(
                "phone_settings",
                Intent().setComponent(
                    ComponentName(
                        "com.android.phone",
                        "com.android.phone.settings.PhoneAccountSettingsActivity",
                    ),
                ),
            ),
            // Legacy AOSP call settings screen.
            SettingsTarget(
                "phone_settings",
                Intent().setComponent(
                    ComponentName(
                        "com.android.phone",
                        "com.android.phone.CallFeaturesSetting",
                    ),
                ),
            ),
            SettingsTarget(
                "app_settings",
                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            ),
            SettingsTarget(
                "app_settings",
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${applicationContext.packageName}"),
                ),
            ),
        )

        return launchFirstWorkingTarget(targets)
    }

    private fun autoStartCandidates(): List<SettingsTarget> {
        val pkg = applicationContext.packageName
        val oemKey = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.US)
        val candidates = mutableListOf<SettingsTarget>()

        fun addComponent(key: String, packageName: String, className: String, configure: (Intent.() -> Unit)? = null) {
            val intent = Intent().setComponent(ComponentName(packageName, className))
            configure?.invoke(intent)
            candidates.add(SettingsTarget(key, intent))
        }

        if (oemKey.contains("xiaomi") || oemKey.contains("redmi") || oemKey.contains("poco")) {
            addComponent(
                "xiaomi_autostart",
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity",
            )
            addComponent(
                "xiaomi_permissions",
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity",
            ) {
                putExtra("extra_pkgname", pkg)
            }
        }

        if (oemKey.contains("realme") || oemKey.contains("oppo") || oemKey.contains("oneplus")) {
            addComponent(
                "oplus_autostart",
                "com.oplus.safe",
                "com.oplus.safe.permission.startup.StartupAppListActivity",
            )
            addComponent(
                "oplus_autostart",
                "com.oplus.safecenter",
                "com.oplus.safecenter.permission.startup.StartupAppListActivity",
            )
            addComponent(
                "oplus_autostart",
                "com.oplus.battery",
                "com.oplus.startupapp.view.StartupAppListActivity",
            )
            addComponent(
                "coloros_autostart",
                "com.coloros.safecenter",
                "com.coloros.safecenter.permission.startup.StartupAppListActivity",
            )
            addComponent(
                "coloros_autostart",
                "com.coloros.safecenter",
                "com.coloros.safecenter.startupapp.StartupAppListActivity",
            )
            addComponent(
                "coloros_power",
                "com.coloros.oppoguardelf",
                "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity",
            )
            addComponent(
                "realme_autostart",
                "com.realme.security",
                "com.realme.security.permission.startup.StartupAppListActivity",
            )
            addComponent(
                "oneplus_autostart",
                "com.oneplus.security",
                "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
            )
            addComponent(
                "oneplus_autostart",
                "com.oneplus.security",
                "com.oneplus.security.defaultapp.view.DefaultAppListActivity",
            )
        }

        if (oemKey.contains("vivo") || oemKey.contains("iqoo")) {
            addComponent(
                "vivo_autostart",
                "com.vivo.permissionmanager",
                "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            )
            addComponent(
                "vivo_autostart",
                "com.vivo.permissionmanager",
                "com.vivo.permissionmanager.activity.PurviewTabActivity",
            )
            addComponent(
                "iqoo_autostart",
                "com.iqoo.secure",
                "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
            )
            addComponent(
                "iqoo_autostart",
                "com.iqoo.secure",
                "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
            )
            addComponent(
                "iqoo_autostart",
                "com.iqoo.secure",
                "com.iqoo.secure.safeguard.PurviewTabActivity",
            )
        }

        if (oemKey.contains("honor") || oemKey.contains("huawei")) {
            addComponent(
                "honor_autostart",
                "com.hihonor.systemmanager",
                "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            )
            addComponent(
                "honor_autostart",
                "com.hihonor.systemmanager",
                "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity",
            )
            addComponent(
                "honor_autostart",
                "com.hihonor.systemmanager",
                "com.hihonor.systemmanager.optimize.process.ProtectActivity",
            )
            addComponent(
                "huawei_autostart",
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            )
            addComponent(
                "huawei_autostart",
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
            )
            addComponent(
                "huawei_autostart",
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.optimize.process.ProtectActivity",
            )
        }

        if (oemKey.contains("samsung")) {
            addComponent(
                "samsung_battery",
                "com.samsung.android.lool",
                "com.samsung.android.sm.battery.ui.BatteryActivity",
            )
            addComponent(
                "samsung_battery",
                "com.samsung.android.lool",
                "com.samsung.android.sm.ui.battery.BatteryActivity",
            )
            addComponent(
                "samsung_battery",
                "com.samsung.android.sm",
                "com.samsung.android.sm.battery.ui.BatteryActivity",
            )
            addComponent(
                "samsung_battery",
                "com.samsung.android.sm",
                "com.samsung.android.sm.ui.battery.BatteryActivity",
            )
            addComponent(
                "samsung_autorun",
                "com.samsung.android.sm_cn",
                "com.samsung.android.sm.ui.ram.AutoRunActivity",
            )
        }

        if (oemKey.contains("tecno") || oemKey.contains("infinix") ||
            oemKey.contains("itel") || oemKey.contains("transsion")
        ) {
            addComponent(
                "transsion_autostart",
                "com.transsion.phonemaster",
                "com.cyin.himgr.autostart.AutoStartActivity",
            )
            addComponent(
                "transsion_autostart",
                "com.transsion.phonemanager",
                "com.transsion.phonemanager.autostart.AutoStartManagementActivity",
            )
            addComponent(
                "transsion_autostart",
                "com.cyin.himgr",
                "com.cyin.himgr.autostart.AutoStartActivity",
            )
            addComponent(
                "transsion_phonemaster",
                "com.transsion.phonemaster",
                "com.transsion.phonemaster.MainActivity",
            )
        }

        if (oemKey.contains("asus")) {
            addComponent(
                "asus_autostart",
                "com.asus.mobilemanager",
                "com.asus.mobilemanager.autostart.AutoStartActivity",
            )
            addComponent(
                "asus_power",
                "com.asus.mobilemanager",
                "com.asus.mobilemanager.powersaver.PowerSaverSettings",
            )
            addComponent(
                "asus_manager",
                "com.asus.mobilemanager",
                "com.asus.mobilemanager.entry.FunctionActivity",
            )
        }

        if (oemKey.contains("lenovo") || oemKey.contains("zuk") || oemKey.contains("motorola")) {
            addComponent(
                "lenovo_autostart",
                "com.lenovo.security",
                "com.lenovo.security.purebackground.PureBackgroundActivity",
            )
            addComponent(
                "zui_autostart",
                "com.zui.safecenter",
                "com.zui.safecenter.permission.startup.StartupAppListActivity",
            )
        }

        if (oemKey.contains("meizu")) {
            addComponent(
                "meizu_autostart",
                "com.meizu.safe",
                "com.meizu.safe.security.SHOW_APPSEC",
            ) {
                putExtra("packageName", pkg)
            }
            addComponent(
                "meizu_autostart",
                "com.meizu.safe",
                "com.meizu.safe.permission.SmartBGActivity",
            )
        }

        if (oemKey.contains("letv") || oemKey.contains("leeco")) {
            addComponent(
                "letv_autostart",
                "com.letv.android.letvsafe",
                "com.letv.android.letvsafe.AutobootManageActivity",
            )
        }

        if (oemKey.contains("nokia") || oemKey.contains("hmd")) {
            addComponent(
                "nokia_power",
                "com.evenwell.powersaving.g3",
                "com.evenwell.powersaving.g3.exception.PowerSaverExceptionActivity",
            )
        }

        return candidates
    }

    private fun openAutoStartSettings(): String {
        val pkgUri = Uri.parse("package:${applicationContext.packageName}")
        val fallbacks = mutableListOf<SettingsTarget>()
        fallbacks.addAll(autoStartCandidates())
        fallbacks.add(
            SettingsTarget(
                "battery_settings",
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            ),
        )
        fallbacks.add(
            SettingsTarget(
                "app_settings",
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
            ),
        )
        fallbacks.add(
            SettingsTarget(
                "system_settings",
                Intent(Settings.ACTION_SETTINGS),
            ),
        )
        return launchFirstWorkingTarget(fallbacks)
    }

    private fun openFullScreenIntentSettings(): String {
        val pkg = applicationContext.packageName
        val pkgUri = Uri.parse("package:$pkg")
        val targets = mutableListOf<SettingsTarget>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            targets.add(
                SettingsTarget(
                    "full_screen_intent",
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri),
                ),
            )
            targets.add(
                SettingsTarget(
                    "full_screen_intent",
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT),
                ),
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            targets.add(
                SettingsTarget(
                    "notification_settings",
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(
                        Settings.EXTRA_APP_PACKAGE,
                        pkg,
                    ),
                ),
            )
        }
        targets.add(
            SettingsTarget(
                "app_settings",
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
            ),
        )
        return launchFirstWorkingTarget(targets)
    }

    private fun openPlayStore(): String {
        return launchFirstWorkingTarget(
            listOf(
                SettingsTarget(
                    "play_store",
                    Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.tts")),
                ),
                SettingsTarget(
                    "web_store",
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.tts"),
                    ),
                ),
            ),
        )
    }

    private fun openTtsSettings(): String {
        return launchFirstWorkingTarget(
            listOf(
                SettingsTarget("tts_settings", Intent("com.android.settings.TTS_SETTINGS")),
                SettingsTarget("system_settings", Intent(Settings.ACTION_SETTINGS)),
            ),
        )
    }

    private fun canResolve(intent: Intent): Boolean {
        return try {
            intent.resolveActivity(applicationContext.packageManager) != null
        } catch (_: Exception) {
            false
        }
    }

    private fun launchFirstWorkingTarget(targets: List<SettingsTarget>): String {
        val currentActivity = activity
        for (target in targets) {
            try {
                val intent = Intent(target.intent)
                if (currentActivity != null) {
                    currentActivity.startActivity(intent)
                } else {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    applicationContext.startActivity(intent)
                }
                return target.key
            } catch (e: Exception) {
                Log.d(TAG, "Target ${target.key} unavailable: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        return "failed"
    }

    private companion object {
        const val TAG = "CarpeTelecomPlugin"
        const val CHANNEL = "com.local.carpe/telecom"
        const val ACTION_TELECOM_COMMAND = "com.local.carpe.TELECOM_COMMAND"
        const val EXTRA_COMMAND = "command"
        const val COMMAND_SCHEDULE = "schedule"
        const val COMMAND_CANCEL = "cancel"
        const val COMMAND_TRIGGER = "trigger"

        const val CONNECTION_SERVICE_CLASS = "com.local.carpe.CarpeConnectionService"
        const val ACCOUNT_ID = "CarpeDiemAccount"
        const val ACCOUNT_LABEL = "Carpe Diem"
        const val ACCOUNT_SHORT_DESC = "Carpe Diem Tasks"
        const val DESIRED_CAPABILITIES = PhoneAccount.CAPABILITY_CALL_PROVIDER
        const val FEATURE_TELECOM = "android.software.telecom"
        const val FEATURE_CONNECTION_SERVICE = "android.software.connectionservice"
    }
}
